package advisor.mysql;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

import static advisor.mysql.WorkloadReleaseIT.*;

class AutoOptimizeIT {
    static final Path BASE=Path.of("benchmarks/business-sql/auto-optimize");
    static JsonNode cli(Path run,String name,int exit,String... args)throws Exception{
        return packaged("target/mysql-plan-advisor-0.1-SNAPSHOT.jar",run,name,exit,args);
    }
    static JsonNode packaged(String jar,Path run,String name,int exit,String... args)throws Exception{
        var command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar",
                jar));
        command.addAll(List.of(args));
        command.addAll(List.of("--auto-optimize","--format","json"));
        Path file=run.resolve(name+".json");
        var proc=new ProcessBuilder(command).redirectOutput(file.toFile()).redirectError(run.resolve(name+".err").toFile()).start();
        try{
            try(var w=proc.getOutputStream()){w.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
            assertTrue(proc.waitFor(150,TimeUnit.SECONDS));assertEquals(exit,proc.exitValue(),file::toString);
        }finally{if(proc.isAlive())proc.destroyForcibly();}
        return M.readTree(file.toFile());
    }
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void packagedAutomatic(String version)throws Exception{
        var image=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("local-fixture");
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        try(image){
            image.start();
            var run=Files.createTempDirectory(Files.createDirectories(Path.of("target","auto-optimize",version)),"run-");
            var url="jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture";
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var s=admin.createStatement()){
                s.execute(Files.readString(BASE.resolve("schema.sql")));
                s.execute("SET SESSION cte_max_recursion_depth=12001");
                s.execute("INSERT INTO orders VALUES(1,'2024-02-29',1,NULL),(2,'2024-02-29 23:59:59.999999',2,NULL),(3,'2024-03-01',1,'x'),(4,NULL,2,'x')");
                s.execute("INSERT INTO orders WITH RECURSIVE seq(n) AS (SELECT 5 UNION ALL SELECT n+1 FROM seq WHERE n<12000) SELECT n,'2023-01-01',3,'y' FROM seq");
                s.execute("ANALYZE TABLE orders");
                for(String user:List.of("reader","limited")){
                    s.execute("CREATE USER '"+user+"'@'%' IDENTIFIED BY 'fixture-pass'");
                    s.execute("GRANT SELECT ON fixture.* TO '"+user+"'@'%'");
                }
                for(String table:List.of("threads","events_statements_history"))
                    s.execute("GRANT SELECT ON performance_schema."+table+" TO 'reader'@'%'");
                s.execute("UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME IN ('events_statements_current','events_statements_history','events_statements_history_long')");
                var meta=M.createObjectNode().put("version",version).put("jar",jarSha256());
                try(var r=s.executeQuery("SELECT VERSION(),@@sql_mode,@@time_zone,@@system_time_zone,COUNT(*) FROM orders")){
                    assertTrue(r.next());assertEquals(version,r.getString(1));assertEquals(12000,r.getInt(5));
                    meta.put("mode",r.getString(2)).put("zone",r.getString(3)).put("systemZone",r.getString(4)).put("rows",r.getInt(5));
                }
                var hash=MessageDigest.getInstance("SHA-256");
                try(var data=s.executeQuery("SELECT id,created_at,state,label FROM orders ORDER BY id")){
                    while(data.next())for(int i=1;i<=4;i++)
                        hash.update((data.getString(i)+"\n").getBytes(StandardCharsets.UTF_8));
                }
                meta.put("dataSha256",HexFormat.of().formatHex(hash.digest()));
                M.writeValue(run.resolve("meta.json").toFile(),meta);
                var input=M.createObjectNode();var rows=input.putArray("classes");
                var profile=M.createObjectNode().put("url",url).put("user","reader").put("sourceSchema","fixture");
                var samples=profile.putObject("samples");
                var names=new ArrayList<String>();
                for(var line:Files.readAllLines(BASE.resolve("controls.tsv")).subList(1,13)){
                    var fields=line.split("\t");
                    if(!fields[1].equals("base")||fields[0].equals("year"))continue;
                    var sql=fields[3];var id=Integer.toHexString(160+names.size()).toUpperCase(Locale.ROOT);
                    add(rows,id,sql.replaceAll("'[^']*'|[0-9]+","?"),""+(100-names.size()),1,sql);
                    samples.putObject(id).put("schema","fixture").put("sha256",HexFormat.of().formatHex(
                            MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
                    names.add(fields[0]);
                }
                var digest=run.resolve("digest.json");M.writeValue(digest.toFile(),input);
                var cfg=run.resolve("profile.json");M.writeValue(cfg.toFile(),profile);
                var priv=run.resolve("complete.json");
                var offline=cli(run,"offline",0,"workload","--digest",digest.toString());
                assertEquals("METADATA_REQUIRED",offline.at("/items/0/optimization/decision/reasonCode").asText());
                s.execute("TRUNCATE TABLE performance_schema.events_statements_history_long");
                var report=cli(run,"report",0,"workload","--mode","compare","--isolated-readonly","--password-stdin",
                        "--target-profile",cfg.toString(),"--digest",digest.toString(),"--include-sql","--private-report",priv.toString());
                assertFalse(report.toString().contains("2024-02-29"));assertFalse(report.toString().contains("_private"));
                var items=report.path("items");assertEquals(names.size(),items.size());
                for(var name:List.of("date","or","both","empty","bag")){
                    var opt=items.get(names.indexOf(name)).path("optimization");
                    assertEquals(name.equals("both")?3:1,opt.path("candidates").size(),()->run+" "+name+" "+opt);
                    assertEquals(switch(name){case "bag","or"->4;case "empty"->0;default->2;},opt.path("resultRows").asInt(-1),opt::toString);
                    assertEquals(9,opt.path("order").size());
                    for(var c:opt.path("candidates")){
                        assertTrue(c.path("equalResults").asBoolean());
                        assertTrue(c.hasNonNull("serverMsMedian"),opt::toString);
                        assertTrue(c.hasNonNull("rowsExaminedMedian"));
                        assertFalse(c.path("accessPlan").isEmpty());
                    }
                }
                var complete=M.readTree(priv.toFile());
                auditRounds(s,rows.get(2).at("/example/query").asText(),complete.at("/items/2"));
                assertTrue(items.get(names.indexOf("indexed")).at("/optimization/candidates").isEmpty());
                assertTrue(items.get(names.indexOf("placeholder")).toString().contains("UNBOUND_PARAMETER"));
                assertTrue(items.get(names.indexOf("overflow")).toString().contains("RESULT_BUDGET_EXCEEDED"));
                extensions(s,run,url);
                BusinessShapeControls.check(s,version,url);
                GroupPageControls.check(s,version,url);
                var negative=M.createObjectNode();
                advisor.cli.ExperimentReader.controls(url,negative);
                s.execute("CREATE TEMPORARY TABLE orders LIKE empty_set");
                var gate=advisor.core.CheckedRowQuery.parseAutomatic(rows.get(0).at("/example/query").asText());
                assertFalse(gate.confirm(admin));negative.put("shadowRejected",true);
                s.execute("DROP TEMPORARY TABLE orders");
                assertTrue(gate.confirm(admin));
                M.writeValue(run.resolve("negative.json").toFile(),negative);
                Path file=run.resolve("date.sql");Files.writeString(file,rows.get(0).at("/example/query").asText());
                for(var user:List.of("limited","reader")){
                    if(user.equals("reader"))s.execute("ALTER TABLE orders DROP KEY ix_created_at,DROP KEY ix_state");
                    var direct=cli(run,user,0,"compare","--url",url,"--user",user,"--sql-file",file.toString(),"--password-stdin","--isolated-readonly");
                    assertTrue(direct.at("/optimization/candidates/0/equalResults").asBoolean(),direct::toString);
                    assertEquals(user.equals("limited"),direct.at("/optimization/decision/status").asText().equals("INCONCLUSIVE"));
                }
            }
        }
    }

    // Read the server-wide history from a different connection. No query text or row data is archived.
    private static void auditRounds(Statement s,String original,JsonNode item)throws Exception{
        var opt=item.path("optimization");
        var sql=new ArrayList<>(List.of(original));
        var sides=new ArrayList<JsonNode>(List.of(opt.path("baseline")));
        var secret=item.path("_private");
        for(var c:opt.path("candidates")){
            var pointer=secret.path("candidatePaths").required(c.path("id").asText()).asText();
            var value=secret.at(pointer);
            assertTrue(value.isTextual());sql.add(value.asText());sides.add(c);
            assertEquals("root/table",c.at("/accessPlan/0/path").asText());
        }
        int count=0,starts=0,ends=0;
        try(var r=s.executeQuery("SELECT SQL_TEXT,ROWS_EXAMINED,TIMER_WAIT FROM performance_schema.events_statements_history_long "+
                "WHERE THREAD_ID=(SELECT THREAD_ID FROM performance_schema.events_statements_history_long WHERE SQL_TEXT='"+
                original.replace("'","''")+"' LIMIT 1) ORDER BY EVENT_ID")){
            while(r.next()){
                String statement=r.getString(1);
                if("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY".equals(statement))starts++;
                if("ROLLBACK".equals(statement)&&count>0)ends++;
                if(!sql.contains(statement))continue;
                assertEquals(1,starts);assertEquals(0,ends);
                int round=count/4;
                int slot=opt.path("order").get(round).get(count%4).asInt();
                assertEquals(sql.get(slot),statement);
                if(round>0){
                    var event=sides.get(slot).path("rounds").get(round-1);
                    assertEquals(r.getLong(2),event.required("rowsExamined").asLong());
                    assertEquals(r.getLong(3)/1e9,event.required("serverMs").asDouble(),1e-9);
                }
                count++;
            }
        }
        assertEquals(36,count);assertTrue(ends>=1);
    }

    private static void extensions(Statement s,Path run,String url)throws Exception{
        s.execute("CREATE TABLE tags(k INT) ENGINE=InnoDB");
        s.execute("INSERT INTO tags VALUES (1),(1),(2),(NULL)");
        s.execute("CREATE TABLE empty_set(id INT NOT NULL PRIMARY KEY,k INT) ENGINE=InnoDB");
        s.execute("CREATE TABLE nulls_set LIKE empty_set");
        s.execute("INSERT INTO nulls_set VALUES (1,NULL),(2,NULL)");
        var cases=Files.readAllLines(BASE.resolve("extended.tsv")).stream().skip(1).map(l->l.split("\t")).toList();
        for(String kind:List.of("group","join","semi","page")){
            var input=M.createObjectNode();var rows=input.putArray("classes");
            var profile=M.createObjectNode().put("url",url).put("user","reader").put("sourceSchema","fixture");
            var samples=profile.putObject("samples");
            var group=cases.stream().filter(c->kind.equals(c[1])).toList();
            for(var fields:group){
                var sql=fields[3];var id=Integer.toHexString(176+rows.size()).toUpperCase(Locale.ROOT);
                add(rows,id,sql.replaceAll("'[^']*'|[0-9]+","?"),""+(100-rows.size()),1,sql);
                samples.putObject(id).put("schema","fixture").put("sha256",HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
            }
            var digest=run.resolve(kind+"-digest.json");M.writeValue(digest.toFile(),input);
            var cfg=run.resolve(kind+"-profile.json");M.writeValue(cfg.toFile(),profile);
            var report=cli(run,kind,0,"workload","--mode","compare","--isolated-readonly","--password-stdin",
                    "--target-profile",cfg.toString(),"--digest",digest.toString(),"--auto-shape",kind);
            for(int i=0;i<group.size();i++){
                var test=group.get(i);int expected=Integer.parseInt(test[2]);
                var opt=report.path("items").get(i).path("optimization");
                if(expected<0){
                    assertEquals("SHAPE_PROOF_MISSING",opt.at("/decision/reasonCode").asText(),opt::toString);
                    assertFalse(opt.has("order"));continue;
                }
                assertEquals(expected,opt.path("resultRows").asInt(-1),()->test[0]+" "+opt);
                assertTrue(opt.at("/candidates/0/equalResults").asBoolean());
                assertEquals(8,opt.at("/candidates/0/rounds").size());
                assertTrue(opt.at("/candidates/0/serverMsMedian").isNumber());
                assertTrue(opt.at("/candidates/0/rowsExaminedMedian").isNumber());
                assertEquals(kind.equals("page"),"TYPED_ORDERED_ROWS".equals(opt.path("comparison").asText()));
            }
        }
    }
}
