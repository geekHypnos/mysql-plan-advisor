package advisor.mysql;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** P01-P08: packaged workload vs independently observed statements in disposable MySQL. */
class PlanDispatchIT {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String SINGLE="SELECT flag FROM screen_fixture";
    private static final String JOIN="SELECT a.flag FROM screen_fixture a JOIN screen_fixture b ON a.flag=b.flag";

    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void screensAndStatementBudget(String version)throws Exception{
        var build=WorkloadReleaseIT.jarSha256();
        var db=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("local-fixture");
        if(version.endsWith(".20"))db.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        try(db){
            db.start();
            var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","plan-dispatch",version)),"run-");
            try(var admin=DriverManager.getConnection(db.getJdbcUrl(),"root",db.getPassword());var s=admin.createStatement()){
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                s.execute("CREATE TABLE screen_fixture(flag INT NOT NULL)");
                s.execute("INSERT INTO screen_fixture VALUES (1),(2),(3),(4)");
                s.execute("ANALYZE TABLE screen_fixture");
                s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
                s.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
                s.execute("SET GLOBAL log_output='TABLE'");
                var profile=JSON.createObjectNode().put("url","jdbc:mysql://"+db.getHost()+":"+db.getMappedPort(3306)+"/fixture")
                        .put("user","reader").put("sourceSchema","source");
                var evidence=JSON.createObjectNode().put("mysql",version).put("jarSha256",build);
                var cases=evidence.putArray("cases");
                double cost=0;
                for(String id:List.of("default","boundary","above","below","disabled","join")){
                    boolean join=id.equals("join"),enabled=!id.equals("default"),disabled=id.equals("disabled");
                    boolean session=enabled && !disabled;
                    String sql=join?JOIN:SINGLE;
                    int rows=switch(id){case "above"->5;case "below"->3;case "disabled"->0;default->4;};
                    var config=JSON.createObjectNode().put("show-warnings",session).put("show-last-query-cost",session)
                            .put("explain-max-rows",rows).put("explain-max-filtered",disabled?0:join?0.01:100)
                            .put("max-query-cost",id.equals("above")?cost:0);
                    config.putArray("explain-warn-select-type").add(disabled?"UNION":"SIMPLE");
                    config.putArray("explain-warn-access-type").add(disabled?"index":"ALL");
                    profile.putObject("samples").putObject("AB").put("schema","source")
                            .put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
                    var input=JSON.createObjectNode();
                    WorkloadReleaseIT.add(input.putArray("classes"),"AB",sql.toLowerCase(Locale.ROOT),"1",1,sql);
                    for(var e:Map.of("profile",profile,"input",input,"config",config).entrySet())
                        JSON.writeValue(dir.resolve(e.getKey()+".json").toFile(),e.getValue());
                    var cmd=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                            "-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--digest",dir.resolve("input.json").toString(),
                            "--target-profile",dir.resolve("profile.json").toString(),"--mode","analyze","--isolated-readonly",
                            "--password-stdin","--format","json","--soar-rule-policy","--soar-config",dir.resolve("config.json").toString()));
                    if(enabled)cmd.add("--soar-explain");
                    var out=dir.resolve(id+".json");
                    s.execute("TRUNCATE TABLE mysql.general_log");
                    s.execute("SET GLOBAL general_log=ON");
                    try{
                        var proc=new ProcessBuilder(cmd).redirectOutput(out.toFile()).redirectError(dir.resolve(id+".err").toFile()).start();
                        try{
                            try(var in=proc.getOutputStream()){in.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
                            assertTrue(proc.waitFor(60,TimeUnit.SECONDS));assertEquals(0,proc.exitValue(),id);
                        }finally{if(proc.isAlive())proc.destroyForcibly();}
                    }finally{s.execute("SET GLOBAL general_log=OFF");}
                    var item=JSON.readTree(out.toFile()).at("/items/0");
                    var record=cases.addObject().put("id",id);
                    record.set("settings",config);
                    record.set("observed",JSON.valueToTree(statements(s,sql,enabled,session)));
                    assertFalse(item.has("_private"));assertFalse(item.has("measurement"));
                    assertEquals(enabled,item.has("traditionalPlan"),id);
                    assertEquals(enabled,item.has("jsonPlanScreen"),id);
                    if(!enabled)continue;
                    var traditional=item.required("traditionalPlan");
                    var json=item.required("jsonPlanScreen");
                    assertEquals("CAPTURED",traditional.required("reasonCode").asText());
                    assertEquals("SELECT_TYPE_UNAVAILABLE",json.required("selectTypeReason").asText());
                    assertEquals(session,traditional.has("session"));
                    if(session){
                        var captured=traditional.required("session");
                        assertEquals("cost units",captured.required("lastQueryCostUnit").asText());
                        assertTrue(captured.required("unavailable").isEmpty());
                        assertTrue(captured.required("warnings").isArray());
                        var value=captured.required("lastQueryCost").asDouble();
                        assertTrue(value>0);
                        if(id.equals("boundary"))cost=value;
                        if(id.equals("above"))assertEquals(cost,value);
                    }
                    for(var screen:List.of(traditional,json)){
                        boolean tabular=screen==traditional;
                        var paths=(tabular?traditional.required("rows"):item.required("originalPlan")).findValuesAsText("path");
                        assertEquals(join?2:1,paths.size());
                        var expected=new HashMap<String,List<String>>();
                        if(!disabled){
                            if(tabular)expected.put("SELECT_TYPE",paths);
                            expected.put("ACCESS_TYPE",paths);
                            if(rows<=4)expected.put("ESTIMATED_ROWS",paths);
                            expected.put("HIGH_FILTERED",List.of(paths.getLast()));
                            if(tabular && !id.equals("above"))expected.put("HIGH_QUERY_COST",List.of("session.lastQueryCost"));
                        }
                        expected.put("NO_REF",List.of(paths.getLast()));
                        var actual=new HashMap<String,List<String>>();
                        for(var f:screen.required("findings")){
                            var loc=f.at("/locations/0");
                            assertEquals(tabular?"traditionalPlan":"originalPlan",loc.required("source").asText());
                            actual.computeIfAbsent(f.required("code").asText(),x->new ArrayList<>()).add(loc.required("path").asText());
                        }
                        assertEquals(expected,actual,id+" "+screen);
                        assertTrue(screen.required("explanations").size()>0);
                        assertFalse(screen.toString().contains("screen_fixture"));
                    }
                    record.set("traditionalPlan",traditional);
                    record.set("jsonPlanScreen",json);
                    record.set("originalPlan",item.required("originalPlan"));
                }
                evidence.set("catalogChange",advisor.cli.CatalogChangeFixture.run(dir,s));
                permissions(s,dir,profile,evidence);
                metadataPairs(s,dir,profile,evidence);
                JSON.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("evidence.json").toFile(),evidence);
            }
        }
    }

    /** The table does not exist until after the independent catalog pagination test. */
    private static void metadataPairs(Statement s,Path dir,ObjectNode profile,ObjectNode evidence)throws Exception{
        s.execute("CREATE TABLE rule_fixture(id INT PRIMARY KEY, v INT, a TEXT, b BLOB)");
        s.execute("INSERT INTO rule_fixture(id,v) VALUES(1,7)");
        s.execute("GRANT SELECT ON fixture.rule_fixture TO 'reader'@'%'");
        record Sample(String rule,boolean positive,String sql){}
        var samples=List.of(
                new Sample("CLA.016",true,"UPDATE rule_fixture SET id=2 WHERE v=7"),
                new Sample("CLA.016",false,"UPDATE rule_fixture SET v=2 WHERE id=1"),
                new Sample("COL.007",true,"ALTER TABLE rule_fixture ADD payload LONGTEXT AFTER id"),
                new Sample("COL.007",false,"ALTER TABLE rule_fixture ADD payload VARCHAR(40) AFTER id"),
                new Sample("ARG.003",true,"SELECT id FROM rule_fixture WHERE id <=> '1'"),
                new Sample("ARG.003",false,"SELECT id FROM rule_fixture WHERE id <=> 1"),
                new Sample("GRP.001",true,"SELECT id FROM rule_fixture WHERE id <=> 1 GROUP BY id"),
                new Sample("GRP.001",false,"SELECT id FROM rule_fixture WHERE v <=> 1 GROUP BY id"));
        var input=JSON.createObjectNode();
        var signed=profile.putObject("samples");var classes=input.putArray("classes");
        for(int i=0;i<samples.size();i++){
            var sql=samples.get(i).sql();var id="D"+i;
            WorkloadReleaseIT.add(classes,id,sql.toLowerCase(Locale.ROOT),Integer.toString(samples.size()-i),1,sql);
            signed.putObject(id).put("schema","source")
                    .put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
        }
        var pf=dir.resolve("pair-profile.json");var digest=dir.resolve("pair-input.json");var out=dir.resolve("pair-public.json");
        JSON.writeValue(pf.toFile(),profile);JSON.writeValue(digest.toFile(),input);
        s.execute("TRUNCATE TABLE mysql.general_log");
        s.execute("SET GLOBAL general_log=ON");
        try{
            var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    "-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--digest",digest.toString(),
                    "--target-profile",pf.toString(),"--mode","analyze","--isolated-readonly",
                    "--password-stdin","--format","json","--soar-rule-policy","--soar-index-advice")
                    .redirectOutput(out.toFile()).redirectError(dir.resolve("pair.err").toFile()).start();
            try{
                try(var in=proc.getOutputStream()){in.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
                assertTrue(proc.waitFor(60,TimeUnit.SECONDS));assertEquals(0,proc.exitValue());
            }finally{if(proc.isAlive())proc.destroyForcibly();}
        }finally{s.execute("SET GLOBAL general_log=OFF");}
        int reads=0;
        try(var rows=s.executeQuery("SELECT argument FROM mysql.general_log WHERE command_type IN ('Query','Execute','Prepare') AND user_host LIKE 'reader%'")){
            while(rows.next()){
                String q=rows.getString(1).strip().toUpperCase(Locale.ROOT);
                assertFalse(q.startsWith("EXPLAIN")||q.startsWith("UPDATE")||q.startsWith("ALTER"));
                if(q.contains("RULE_FIXTURE")){
                    assertTrue(q.startsWith("SHOW ") || q.contains("INFORMATION_SCHEMA."),"non-metadata read");
                    if(q.startsWith("SHOW CREATE TABLE"))reads++;
                }
            }
        }
        assertTrue(reads>=samples.size(),"missing dictionary reads: "+reads);
        var items=JSON.readTree(out.toFile()).required("items");
        assertEquals(samples.size(),items.size());
        var records=evidence.putObject("metadataPairs").put("showCreateReads",reads).put("sampleExecutions",0).putArray("cases");
        for(int i=0;i<samples.size();i++){
            var expected=samples.get(i);var item=items.get(i);
            assertEquals("D"+i,item.required("checksum").asText());
            assertFalse(item.has("_private")||item.has("measurement")||item.has("originalPlan"));
            var mode=item.at("/verification/reasonCode").asText();
            assertEquals(i<4?"METADATA_ONLY":"INDEX_METADATA_ONLY",mode,expected.rule());
            var hits=item.required("findings").findParents("code").stream()
                    .filter(f->expected.rule().equals(f.path("code").asText())).toList();
            assertEquals(expected.positive()?1:0,hits.size(),expected.rule());
            var row=records.addObject().put("rule",expected.rule()).put("positive",expected.positive()).put("verification",mode);
            if(hits.isEmpty())continue;
            var hit=hits.getFirst();var spans=row.putArray("spans");
            row.put("level",hit.required("severity").asText());
            for(var location:hit.required("locations")){
                var span=location.required("span");
                int a=span.required("start").asInt(),b=span.required("end").asInt();
                assertTrue(a>=0 && a<b && b<=expected.sql().length());
                spans.addArray().add(a).add(b);
            }
            assertFalse(spans.isEmpty());
            if(expected.rule().equals("CLA.016"))assertEquals("PRIMARY_KEY_ASSIGNMENT",hit.required("reasonCode").asText());
            if(expected.rule().equals("COL.007")){
                assertEquals(2,hit.required("threshold").asInt());
                assertTrue(hit.path("locations").findValuesAsText("value").contains("3"));
            }
        }
        try(var result=s.executeQuery("SELECT * FROM rule_fixture")){
            assertEquals(4,result.getMetaData().getColumnCount());
            assertTrue(result.next());assertEquals(1,result.getInt("id"));assertEquals(7,result.getInt("v"));assertFalse(result.next());
        }
    }

    private static void permissions(Statement s,Path dir,ObjectNode profile,ObjectNode evidence)throws Exception{
        s.execute("CREATE TABLE private_fixture(flag INT PRIMARY KEY)");
        s.execute("CREATE TABLE visible_keys(a INT,b INT,KEY idx_a(a),KEY idx_ab(a,b))");
        s.execute("REVOKE SELECT ON fixture.* FROM 'reader'@'%'");
        s.execute("GRANT SELECT ON fixture.screen_fixture TO 'reader'@'%'");
        s.execute("GRANT SELECT ON fixture.visible_keys TO 'reader'@'%'");
        var input=JSON.createObjectNode();
        var samples=profile.putObject("samples");
        var classes=input.putArray("classes");
        var queries=List.of("SELECT flag FROM private_fixture","SELECT absent_flag FROM screen_fixture",SINGLE);
        for(int i=0;i<queries.size();i++){
            String sql=queries.get(i),id=List.of("AA","BB","CC").get(i);
            WorkloadReleaseIT.add(classes,id,sql.toLowerCase(Locale.ROOT),Integer.toString(3-i),1,sql);
            samples.putObject(id).put("schema","source")
                    .put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
        }
        for(var e:Map.of("profile",profile,"input",input).entrySet())JSON.writeValue(dir.resolve(e.getKey()+".json").toFile(),e.getValue());
        var out=dir.resolve("permissions.json");
        var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--digest",dir.resolve("input.json").toString(),
                "--target-profile",dir.resolve("profile.json").toString(),"--mode","analyze","--isolated-readonly",
                "--password-stdin","--format","json","--soar-rule-policy","--soar-explain","--soar-schema-index-page","8")
                .redirectOutput(out.toFile()).redirectError(dir.resolve("permissions.err").toFile()).start();
        try{
            try(var in=proc.getOutputStream()){in.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
            assertTrue(proc.waitFor(60,TimeUnit.SECONDS));assertEquals(1,proc.exitValue());
        }finally{if(proc.isAlive())proc.destroyForcibly();}
        var report=JSON.readTree(out.toFile());
        var errors=evidence.putArray("explainErrors");
        for(int i=0;i<2;i++){
            var item=report.at("/items/"+i);
            assertEquals(i==0?"AA":"BB",item.required("checksum").asText());
            var failure=item.required("diagnosis");
            assertEquals("ERR.002",failure.required("upstreamCode").asText());
            assertEquals(i==0?1142:1054,failure.required("mysqlErrno").asInt());
            assertEquals(i==0?"EXPLAIN_PERMISSION_DENIED":"EXPLAIN_SERVER_REJECTED",failure.required("reasonCode").asText());
            assertFalse(item.has("originalPlan") || item.has("jsonPlanScreen") || item.has("measurement"));
            assertFalse(failure.toString().contains("private_fixture") || failure.toString().contains("absent_flag"));
            errors.add(failure);
        }
        assertEquals("ANALYZE_ONLY",report.at("/items/2/verification/reasonCode").asText());
        var page=report.required("schemaIndexReview");
        assertEquals("VISIBLE_BASE_TABLES_PAGE",page.required("scope").asText());
        assertEquals("PARTIAL",page.required("reasonCode").asText());
        assertEquals(2,page.required("inspectedTableCount").asInt());
        assertEquals(1,page.required("completeTableCount").asInt());
        assertEquals(1,page.required("partialTableCount").asInt());
        assertEquals(0,page.required("failedTableCount").asInt());
        assertFalse(page.required("executedDdl").asBoolean(true));
        assertFalse(page.toString().contains("private_fixture") || page.toString().contains("ERR.003"));
        assertEquals("fixture.visible_keys",page.at("/tables/1/table").asText());
        assertEquals("idx_a",page.at("/tables/1/overlaps/0/shorter").asText());
        evidence.set("visiblePage",page);
    }

    private static List<String> statements(Statement s,String sql,boolean enabled,boolean session)throws SQLException{
        var events=new ArrayList<String>();var threads=new HashSet<Long>();
        // This isolated, truncated CSV is an append log. Scan the stopped log sequentially:
        // event_time is wall time and can go backwards in a VM or tie for adjacent requests.
        try(var table=s.executeQuery("SELECT ENGINE FROM information_schema.tables WHERE table_schema='mysql' AND table_name='general_log'")){
            assertTrue(table.next());
            assertEquals("CSV",table.getString(1));
        }
        try(var r=s.executeQuery("SELECT thread_id,argument FROM mysql.general_log WHERE command_type IN ('Query','Execute') AND user_host LIKE 'reader%'")){
            boolean adjacent=false;
            while(r.next()){
                String q=r.getString(2).strip();
                if(adjacent)assertEquals("SHOW WARNINGS",q);
                adjacent=false;
                if(q.equals("EXPLAIN FORMAT=JSON "+sql))events.add("JSON");
                else if(q.equals("EXPLAIN FORMAT=TRADITIONAL "+sql)){events.add("TRADITIONAL");adjacent=session;}
                else if(q.equals("SHOW WARNINGS"))events.add("WARNINGS");
                else if(q.equals("SHOW SESSION STATUS WHERE Variable_name = 'Last_query_cost'"))events.add("COST");
                else{
                    assertFalse(q.startsWith("EXPLAIN") || q.toUpperCase(Locale.ROOT).contains("FROM SCREEN_FIXTURE"));
                    continue;
                }
                threads.add(r.getLong(1));
            }
        }
        assertEquals(1,threads.size());
        assertEquals(session?List.of("JSON","TRADITIONAL","WARNINGS","COST"):enabled?List.of("JSON","TRADITIONAL"):List.of("JSON"),events);
        return events;
    }
}
