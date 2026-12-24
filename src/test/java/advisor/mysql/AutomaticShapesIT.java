package advisor.mysql;

import advisor.core.AnalyzeOptions;
import advisor.core.AutomaticShape;
import advisor.core.MysqlAdvisor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.mysql.AutoOptimizeIT.*;
import static advisor.mysql.BusinessShapeControls.sha;
import static advisor.mysql.WorkloadReleaseIT.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fixed inputs and independent typed oracles. Only the packaged commands select candidates. */
class AutomaticShapesIT {
    private static final String RUN=UUID.randomUUID().toString();
    private static final String OLD="151b36b8ccfa187fcc3aeb353192275688211038c834b3b9637977beb890a2fe";
    private static final String SCHEMA="76b38d59b4a6bcf3a49bb77f24b05aa06b0174f317fa2100b65a56e38ad43d63";
    private static final String CASES="4e6d308c183601275c07477eba5c62686e26da498ccfb8c7cea5afe268a143cb";
    private static final Path DDL=BASE.resolve("automatic-v062.sql"), MANIFEST=BASE.resolve("automatic-v062.tsv");
    private final String old=System.getenv("MPA_V062_JAR");
    private Path run;
    private String url;

    private record Trial(String id,String shape,String sql,String legacy,String expected,int rows,String labels,String oracle){
        boolean ordered(){return sql.contains("ORDER BY");}
        boolean measured(){return expected.equals("MEASURED");}
    }
    private static String hash(String sql)throws Exception{return sha(sql.getBytes(StandardCharsets.UTF_8));}
    private static List<Trial> trials()throws Exception{
        assertEquals(CASES,sha(Files.readAllBytes(MANIFEST)));
        assertEquals(SCHEMA,sha(Files.readAllBytes(DDL)));
        var originals=new HashMap<Integer,String>();
        for(var row:M.readTree(Path.of("src/test/resources/fixtures/soar-rewrite-13.json").toFile()).required("cases"))
            originals.put(row.required("line").asInt(),row.required("original").asText());
        var tests=new ArrayList<Trial>();
        var delta=new LinkedHashMap<String,String[]>();
        for(var line:Files.readAllLines(BASE.resolve("automatic-v063.tsv")).stream().skip(1).toList()){
            var fields=line.split("\t");
            assertNull(delta.put(fields[0],fields));
        }
        for(var row:Files.readAllLines(MANIFEST).stream().skip(1).toList()){
            var f=row.split("\t",-1);
            var extra=delta.remove(f[0]);
            if(extra==null && f[9].equals("UNTESTED"))continue;
            if(extra==null)f[8]=f[2];
            else {
            f[2]=extra[1];f[8]=f[2].equals("orKeys")?"default":"semi,semiKeys";
            f[9]="MEASURED";f[10]=""+extra[4].split(";").length;f[11]=extra[3];f[12]=extra[4];
            }
            int line=Integer.parseInt(f[5]);
            var sql=switch(f[4]){
                case "synthetic" -> f[7];
                case "rewrite_test.go" -> originals.get(line);
                case "or-join-cases.txt","subquery-contexts.txt" ->
                    Files.readAllLines(BASE.resolveSibling("parity").resolve("direct").resolve(f[4])).get(line-1);
                default -> throw new IllegalArgumentException(f[4]);
            };
            assertEquals(f[6],hash(sql),f[0]);
            tests.add(new Trial(f[0],f[2],sql,f[8],f[9],f[10].equals("-")?-1:Integer.parseInt(f[10]),f[11],f[12]));
        }
        assertTrue(delta.isEmpty());assertEquals(41,tests.size());
        return tests;
    }

    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44","8.4.4"})
    void packagedShapes(String version)throws Exception{
        boolean focused=Boolean.getBoolean("v063.focus");
        org.junit.jupiter.api.Assumptions.assumeTrue(!focused || version.equals("8.0.44"));
        assertNotNull(old,"MPA_V062_JAR must point at the verified archive");
        assertEquals(OLD,sha(Files.readAllBytes(Path.of(old))));
        var tests=trials();
        var imageName=IndexLabFixture.version(version);
        var meta=M.createObjectNode().put("version",version).put("image",imageName).put("jar",jarSha256())
                .put("runId",RUN).put("baseline",OLD).put("schema",SCHEMA).put("cases",CASES).put("seed",1);
        IndexLabFixture.engine();
        var image=MysqlTestFixture.container(imageName).withDatabaseName("fixture")
                .withPassword("local-fixture").withImagePullPolicy(img->false);
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        try(image){
            image.start();
            run=Files.createDirectory(Files.createDirectories(Path.of("target","automatic-v063")).resolve(version),
                    java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
            url="jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture";
            try(var root=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var admin=root.createStatement()){
                seed(admin,version);
                meta.put("delta",sha(Files.readAllBytes(BASE.resolve("automatic-v063.tsv"))))
                        .put("fixture",sha(Files.readAllBytes(BASE.resolve("automatic-v063.sql"))))
                        .put("focused",focused).put("baseRows",100000).put("scenarios",tests.size());
                var results=meta.putObject("results");
                try(var c=DriverManager.getConnection(url,"reader","fixture-pass");var reader=c.createStatement()){
                    if(System.getenv("MPA_V064_JAR")!=null)
                        countRange(admin,c,meta.putObject("countRange"));
                    if(!focused)for(var shape:List.of("joinKeys","semiKeys","groupFilter"))
                        matrix(admin,reader,shape,tests.stream().filter(t->t.legacy.equals(shape)).toList(),results);
                    for(var sql:Files.readAllLines(BASE.resolve("automatic-v063.sql")))admin.execute(sql);
                    for(var shape:List.of("orKeys","semiKeys")){
                        var delta=tests.stream().filter(t->t.shape.equals(shape) && !t.legacy.equals(shape)).toList();
                        matrix(admin,reader,"extra-"+shape,delta,results);
                        for(var test:delta)variants(admin,reader,test);
                    }
                }
                for(String anchor:List.of("go738","semi9"))
                    issuance(admin,tests.stream().filter(t->t.id.equals(anchor)).findFirst().orElseThrow());
                if(!focused){
                    // These controls run only after the frozen cases, never as new coverage.
                    for(String anchor:List.of("join1","semi22","go218"))
                        issuance(admin,tests.stream().filter(t->t.id.equals(anchor)).findFirst().orElseThrow());
                    scale(admin,tests);
                    distributions(admin,tests.stream().filter(t->t.id.equals("semiAnd")).findFirst().orElseThrow());
                    controls(admin,image.getPassword(),tests.stream().filter(t->t.id.equals("join1")).findFirst().orElseThrow(),meta.putObject("controls"));
                    try(var r=admin.executeQuery("SELECT COUNT(*) FROM performance_schema.threads WHERE PROCESSLIST_USER IN ('reader','excess')")){
                        assertTrue(r.next());assertEquals(0,r.getInt(1));
                    }
                }
                try(var c=DriverManager.getConnection(url,"reader","fixture-pass")){
                    EffectiveControls.verify(admin,c,meta.putObject("effective66"));
                }
                assertEquals(meta.required("jar").asText(),jarSha256());
                assertEquals(OLD,sha(Files.readAllBytes(Path.of(old))));
                M.writeValue(run.resolve("meta.json").toFile(),meta);
            }
        }
    }

    private static void seed(Statement admin,String version)throws Exception{
        for(var sql:Files.readAllLines(DDL))admin.execute(sql);
        try(var r=admin.executeQuery("SELECT VERSION(),COUNT(*),SUM(state='NY'),(SELECT COUNT(*) FROM tags),"+
                "(SELECT COUNT(*) FROM regions),(SELECT COUNT(*) FROM Drivers) FROM orders")){
            assertTrue(r.next());assertEquals(version,r.getString(1));assertEquals(100000,r.getInt(2));
            assertEquals(99880,r.getInt(3));assertEquals(8,r.getInt(4));assertEquals(3,r.getInt(5));assertEquals(6,r.getInt(6));
        }
        admin.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
        for(var scope:List.of("fixture.*","performance_schema.threads","performance_schema.events_statements_history"))
            admin.execute("GRANT SELECT ON "+scope+" TO 'reader'@'%'");
        admin.execute("UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME IN "+
                "('events_statements_current','events_statements_history','events_statements_history_long')");
    }

    private void variants(Statement admin,Statement reader,Trial test)throws Exception{
        var candidate=M.readTree(run.resolve(test.id+"-private.json").toFile()).at("/_private/candidateSql/0").asText();
        if(test.shape.equals("orKeys"))return;
        admin.execute("INSERT INTO t2(id) VALUES(3)");
        boolean filtered=test.id.equals("semi9") || test.id.equals("semi12") || test.id.equals("semi25");
        for(String distribution:List.of("extra-key","empty","null-only")){
            if(!distribution.equals("extra-key"))admin.execute("TRUNCATE t2");
            if(distribution.equals("null-only"))admin.execute("INSERT INTO t2(id) VALUES(NULL)");
            String bag=distribution.equals("extra-key")?(filtered?"1;1;2":"1;1;2;3"):"";
            var expected=new Trial(test.id,test.shape,test.sql,test.legacy,test.expected,bag.isEmpty()?0:bag.split(";").length,test.labels,bag);
            checkRows(reader,expected,test.sql);
            checkRows(reader,expected,candidate);

        }
        admin.execute("INSERT INTO t2(id) VALUES(1),(1),(2)");
    }

    private void matrix(Statement admin,Statement reader,String batch,List<Trial> group,ObjectNode results)throws Exception{
        String shape=group.getFirst().shape;
        assertTrue(group.size()<=10 && group.stream().allMatch(t->t.shape.equals(shape) && t.legacy.equals(group.getFirst().legacy)));

        var input=M.createObjectNode();var classes=input.putArray("classes");
        var profile=M.createObjectNode().put("url",url).put("user","reader").put("sourceSchema","fixture");
        var samples=profile.putObject("samples");
        for(var test:group){
            String key=checksum(classes.size());
            add(classes,key,"fixture "+key,""+(100-classes.size()),1,test.sql);
            samples.putObject(key).put("schema","fixture").put("sha256",hash(test.sql));
        }
        var digest=run.resolve(batch+"-digest.json");M.writeValue(digest.toFile(),input);
        var cfg=run.resolve(batch+"-profile.json");M.writeValue(cfg.toFile(),profile);
        var args=List.of("workload","--mode","compare","--isolated-readonly","--password-stdin","--top","10",
                "--target-profile",cfg.toString(),"--digest",digest.toString());
        for(String legacy:group.getFirst().legacy.split(",")){
            var command=new ArrayList<>(args);
            if(!legacy.equals("default"))command.addAll(List.of("--auto-shape",legacy));
            var baseline=packaged(old,run,batch+"-old-"+legacy,0,command.toArray(String[]::new));
            assertEquals(group.size(),baseline.required("items").size());
            for(int i=0;i<group.size();i++)assertEquals(checksum(i),baseline.at("/items/"+i+"/checksum").asText());
        }

        var priv=run.resolve(batch+"-private.json");
        var command=new ArrayList<>(args);
        command.addAll(List.of("--auto-shape",shape,"--include-sql","--private-report",priv.toString()));
        admin.execute("TRUNCATE TABLE performance_schema.events_statements_history_long");
        var report=cli(run,batch,0,command.toArray(String[]::new));
        var publicItems=report.required("items");
        var privateItems=M.readTree(priv.toFile()).required("items");
        assertFalse(report.toString().contains("_private"));
        assertEquals(group.size(),publicItems.size());assertEquals(group.size(),privateItems.size());
        for(int i=0;i<group.size();i++){
            var test=group.get(i);
            var item=publicItems.get(i);
            assertEquals(checksum(i),item.required("checksum").asText());
            if(!test.measured()){
                assertEquals(test.expected,item.at("/verification/reasonCode").asText(),test.id);
                assertFalse(item.path("optimization").has("order"),test.id);
                continue;
            }
            var secret=privateItems.get(i).required("_private");
            assertEquals(test.sql,secret.required("sourceSql").asText());
            var candidate=secret.at("/candidateSql/0").asText();
            assertFalse(candidate.isBlank());assertNotEquals(test.sql,candidate);
            complete(item,test);
            audit(admin,test.sql,candidate,item.required("optimization"));
            results.putObject(test.id).put("typed",true).put("checksum",checksum(i)).put("rows",test.rows)
                    .put("candidateSha256",hash(candidate)).put("workloadRequests",18);
        }
        for(var test:group)if(test.measured()){
            var candidate=privateItems.get(group.indexOf(test)).at("/_private/candidateSql/0").asText();
            checkRows(reader,test,test.sql);checkRows(reader,test,candidate);
            admin.execute("TRUNCATE TABLE performance_schema.events_statements_history_long");
            var single=single(test.id,"reader",shape,test.sql,0);
            complete(single,test);
            var saved=M.readTree(run.resolve(test.id+"-private.json").toFile());
            assertEquals(test.sql,saved.required("sql").asText());
            assertEquals(candidate,saved.at("/_private/candidateSql/0").asText());
            audit(admin,test.sql,candidate,single.required("optimization"));
            results.withObjectProperty(test.id).put("compareRequests",18);
            if(test.id.equals("go218"))advisor.cli.BusinessMismatch.check(reader,test.sql,candidate,test.sql+" DESC",true);
            if(test.id.equals("semi22"))advisor.cli.BusinessMismatch.check(reader,test.sql,candidate,
                    "SELECT a.id FROM t1 a JOIN t2 b ON a.id=b.id WHERE b.id=1",false);
            if(test.id.equals("join1"))advisor.cli.BusinessMismatch.check(reader,test.sql,candidate,test.sql.replace("=4","=3"),false);
        }
    }
    private static String checksum(int i){return String.format(Locale.ROOT,"%02X",160+i);}
    private JsonNode single(String name,String user,String shape,String sql,int exit)throws Exception{
        var file=Files.writeString(run.resolve(name+".sql"),sql);
        return cli(run,name,exit,"compare","--isolated-readonly","--password-stdin","--user",user,
                "--url",url,"--auto-shape",shape,"--sql-file",file.toString(),"--save-json",run.resolve(name+"-private.json").toString());
    }
    private static void complete(JsonNode item,Trial test){
        assertFalse(item.has("sql")||item.has("_private"));
        var opt=item.required("optimization");
        assertEquals(1,opt.required("candidates").size(),test.id);
        assertEquals(switch(test.shape){case "joinKeys","orKeys"->"or2in";case "semiKeys"->"sub2join";case "groupFilter"->"having";default->throw new AssertionError(test.shape);},
                opt.at("/candidates/0/soarRule").asText());
        assertTrue(opt.at("/candidates/0/planNotes").isArray());
        assertEquals(test.rows,opt.required("resultRows").asInt(),test.id);
        assertTrue(opt.at("/candidates/0/equalResults").asBoolean(),test.id);
        assertEquals(test.ordered(),opt.path("comparison").asText().equals("TYPED_ORDERED_ROWS"));
        assertEquals(9,opt.required("order").size());
        for(var path:List.of("/baseline","/candidates/0")){
            var side=opt.at(path);
            assertEquals(8,side.required("rounds").size());
            assertTrue(side.hasNonNull("serverMsMedian")&&side.hasNonNull("rowsExaminedMedian"),test.id);
        }
    }
    private static void checkRows(Statement reader,Trial test,String sql)throws SQLException{
        var actual=new ArrayList<String>();
        try(var r=reader.executeQuery(sql)){
            var md=r.getMetaData();
            var labels=new StringJoiner(",");
            for(int i=1;i<=md.getColumnCount();i++)labels.add(md.getColumnLabel(i)+":"+JDBCType.valueOf(md.getColumnType(i)));
            assertEquals(test.labels,labels.toString(),test.id);
            while(r.next()){
                var row=new StringJoiner(",");
                for(int i=1;i<=md.getColumnCount();i++)row.add(Objects.toString(r.getString(i),"NULL"));
                actual.add(row.toString());
            }
        }
        if(!test.ordered())Collections.sort(actual);
        assertEquals(test.rows,actual.size(),test.id);
        assertTrue(test.rows==0||test.oracle.equals(String.join(";",actual)),test.id);
    }

    // Cross-check CLI order and readings from the administrator, never archive result rows.
    private static void audit(Statement admin,String source,String candidate,JsonNode opt)throws SQLException{
        // Match only the actual statement sent by the executor (one terminal delimiter removed).
        source=source.strip().replaceFirst(";$","").stripTrailing();
        candidate=candidate.strip().replaceFirst(";$","").stripTrailing();
        // Different originals can render the same Q1. Attribute by the unique Q0 session first.
        int seen=0;
        long thread;
        try(var q=admin.getConnection().prepareStatement("SELECT DISTINCT THREAD_ID FROM "+
                "performance_schema.events_statements_history_long WHERE BINARY SQL_TEXT=BINARY ?")){
            q.setString(1,source);
            try(var ids=q.executeQuery()){
                assertTrue(ids.next());
                thread=ids.getLong(1);
                assertFalse(ids.next());
            }
        }
        try(var r=admin.executeQuery("SELECT THREAD_ID,SQL_TEXT,ROWS_EXAMINED,TIMER_WAIT "+
                "FROM performance_schema.events_statements_history_long ORDER BY THREAD_ID,EVENT_ID")){
            while(r.next()){
                String sql=r.getString(2);
                if(!source.equals(sql)&&!candidate.equals(sql))continue;
                if(thread!=r.getLong(1))continue;
                assertTrue(seen<18);
                int round=seen/2,slot=source.equals(sql)?0:1;
                assertEquals(slot,opt.path("order").get(round).get(seen%2).asInt());
                if(round>0){
                    var reading=opt.at(slot==0?"/baseline":"/candidates/0").path("rounds").get(round-1);
                    assertEquals(r.getLong(3),reading.required("rowsExamined").asLong());
                    assertEquals(r.getLong(4)/1e9,reading.required("serverMs").asDouble(),1e-9);
                }
                seen++;
            }
        }
        assertEquals(18,seen);
    }

    private void issuance(Statement admin,Trial test)throws Exception{
        var shape=AutomaticShape.Kind.valueOf(test.shape);
        var prepared=new MysqlAdvisor().prepareAutomatic(test.sql,AnalyzeOptions.DEFAULT,shape);
        try(var reader=DriverManager.getConnection(url,"reader","fixture-pass")){
            reader.setReadOnly(true);
            reader.setAutoCommit(false);
            var candidate=prepared.inspectAutomatic(reader,true).alternatives().choices().getFirst().sql();
            assertThrows(IllegalArgumentException.class,()->prepared.explainGenerated(reader,candidate+" LIMIT 1"));
            assertThrows(IllegalArgumentException.class,()->prepared.explainGenerated(reader,candidate));
            prepared.inspectAutomatic(reader,true);
            assertThrows(IllegalArgumentException.class,()->prepared.explainGenerated(admin.getConnection(),candidate));
            prepared.inspectAutomatic(reader,true);
            prepared.explainGenerated(reader,candidate);
            assertThrows(IllegalArgumentException.class,()->prepared.explainGenerated(reader,candidate));
            prepared.inspectAutomatic(reader,true);
            String name=prepared.extension().table();
            admin.execute("CREATE TEMPORARY TABLE "+name+" (unrelated INT)");
            try{
                assertThrows(IllegalArgumentException.class,()->prepared.inspectAutomatic(admin.getConnection(),true));
                assertThrows(IllegalArgumentException.class,()->prepared.explainGenerated(reader,candidate));
            }finally{admin.execute("DROP TEMPORARY TABLE "+name);}
            reader.rollback();
        }
    }

    private void scale(Statement admin,List<Trial> tests)throws Exception{
        assertEquals(100000,admin.executeUpdate("INSERT INTO city SELECT 99,NULL,99,99 FROM orders"));
        assertEquals(100000,admin.executeUpdate("INSERT INTO t2(id) SELECT 1 FROM orders"));
        for(String variant:List.of("scan","indexed")){
            if(variant.equals("indexed")){
                admin.execute("CREATE INDEX ix_a ON city(col1)");
                admin.execute("CREATE INDEX ix_b ON city(col2)");
                admin.execute("CREATE INDEX ix_id ON t2(id)");
            }
            admin.execute("ANALYZE TABLE city,t2");
            for(String id:List.of("go738","semi9")){
                var test=tests.stream().filter(t->t.id.equals(id)).findFirst().orElseThrow();
                var name=id+"-"+variant;
                var candidate=M.readTree(run.resolve(id+"-private.json").toFile()).at("/_private/candidateSql/0").asText();
                checkRows(admin,test,test.sql);
                checkRows(admin,test,candidate);
                admin.execute("TRUNCATE TABLE performance_schema.events_statements_history_long");
                var result=single(name,"reader",test.shape,test.sql,0);
                complete(result,test);
                assertEquals(candidate,M.readTree(run.resolve(name+"-private.json").toFile()).at("/_private/candidateSql/0").asText());
                audit(admin,test.sql,candidate,result.required("optimization"));
            }
        }
    }

    private void distributions(Statement admin,Trial test)throws Exception{
        var saved=M.readTree(run.resolve(test.id+"-private.json").toFile());
        String candidate=saved.at("/_private/candidateSql/0").asText();
        // The original 100000:8 case is the fourth point. Keep the same SQL and matching keys.
        assertEquals(100000,admin.executeUpdate("INSERT INTO tags SELECT 7,1,1,1 FROM orders"));
        for(String scenario:List.of("duplicates","smallOuter","noInnerIndex")){
            if(scenario.equals("smallOuter")){
                admin.execute("TRUNCATE TABLE orders");
                admin.execute("INSERT INTO orders(id) VALUES (1),(3),(4)");
            }
            if(scenario.equals("noInnerIndex"))admin.execute("ALTER TABLE tags DROP INDEX ix_k");
            admin.execute("ANALYZE TABLE orders,tags");
            checkRows(admin,test,test.sql);checkRows(admin,test,candidate);
            admin.execute("TRUNCATE TABLE performance_schema.events_statements_history_long");
            var item=single(scenario,"reader",test.shape,test.sql,0);
            complete(item,test);
            var evidence=M.readTree(run.resolve(scenario+"-private.json").toFile());
            assertEquals(candidate,evidence.at("/_private/candidateSql/0").asText());
            audit(admin,test.sql,candidate,item.required("optimization"));
        }
    }

    private void controls(Statement admin,String rootPassword,Trial test,ObjectNode flags)throws Exception{
        var prepared=new MysqlAdvisor().prepareAutomatic(test.sql,AnalyzeOptions.DEFAULT,AutomaticShape.Kind.valueOf(test.shape));
        admin.execute("CREATE TEMPORARY TABLE t LIKE u");
        try{assertFalse(prepared.extension().confirm(admin.getConnection()));}
        finally{admin.execute("DROP TEMPORARY TABLE t");}
        flags.put("shadowRejected",true);

        admin.execute("CREATE USER 'excess'@'%' IDENTIFIED BY 'fixture-pass'");
        admin.execute("GRANT SELECT,UPDATE ON fixture.* TO 'excess'@'%'");
        var denied=single("excess","excess",test.shape,test.sql,1);
        assertEquals("TARGET_NOT_READ_ONLY",denied.at("/verification/reasonCode").asText());
        assertFalse(denied.path("optimization").has("order"));
        flags.put("excessiveGrantRejected",true);

        String padded=test.sql.replace(" from "," ".repeat(1600)+"from ");
        admin.execute("TRUNCATE TABLE performance_schema.events_statements_history_long");
        var truncated=single("truncated","reader",test.shape,padded,0);
        missing(truncated,"UNATTRIBUTED_COUNTERS");
        try(var r=admin.executeQuery("SELECT SQL_TEXT FROM performance_schema.events_statements_history_long "+
                "WHERE SQL_TEXT LIKE 'select x.id        %'")){
            assertTrue(r.next());assertTrue(r.getString(1).length()<padded.length());
        }
        flags.put("truncated",true);
        try(var lock=DriverManager.getConnection(url,"root",rootPassword);var locker=lock.createStatement()){
            disconnect(admin,locker,test);
        }
        flags.put("disconnected",true);

        admin.execute("REVOKE SELECT ON performance_schema.events_statements_history FROM 'reader'@'%'");
        missing(single("revoked","reader",test.shape,test.sql,0),"COUNTERS_PERMISSION_DENIED");
        flags.put("counterRevoked",true);
    }
    private static void missing(JsonNode sample,String reason){
        assertEquals("INCONCLUSIVE",sample.at("/optimization/decision/status").asText());
        assertTrue(sample.at("/optimization/decision/winner").isNull());
        assertEquals(reason,sample.at("/optimization/baseline/rounds/0/reasonCode").asText());
    }
    private void disconnect(Statement admin,Statement locker,Trial test)throws Exception{
        // Only the disposable reader process, blocked on this test's own metadata lock.
        try(var workers=Executors.newSingleThreadExecutor()){
            locker.execute("LOCK TABLES t WRITE");
            Future<JsonNode> result;
            try{
                result=workers.submit(()->single("disconnect","reader",test.shape,test.sql,1));
                long id=0,end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
                while(id==0&&System.nanoTime()<end&&!result.isDone()){
                    try(var r=admin.executeQuery("SELECT PROCESSLIST_ID FROM performance_schema.threads "+
                            "WHERE PROCESSLIST_USER='reader' AND PROCESSLIST_DB='fixture' AND PROCESSLIST_STATE LIKE 'Waiting for table%'")){
                        if(r.next()){id=r.getLong(1);assertFalse(r.next());}
                    }
                    if(id==0)Thread.sleep(30);
                }
                assertTrue(id>0);
                admin.execute("KILL CONNECTION "+id);
            }finally{locker.execute("UNLOCK TABLES");}
            var failed=result.get(15,TimeUnit.SECONDS);
            assertEquals("FAILED",failed.at("/verification/status").asText());
            assertFalse(failed.path("optimization").has("order"));
        }
    }

    private void countRange(Statement admin,Connection c,ObjectNode evidence)throws Exception{
        String old=System.getenv("MPA_V064_JAR");
        String digest64=sha(Files.readAllBytes(Path.of(old)));
        assertEquals("852e32332e990154e464e8c1ad55e82ad398fe660b58fd7d0974d2e01ed7f6e6",digest64);
        admin.execute("CREATE TABLE cnt65(k INT, z INT, u INT UNSIGNED, label VARCHAR(10))");
        var sdk=new MysqlAdvisor();
        String sql="SELECT COUNT(k) AS n, COUNT(z) AS nz FROM cnt65 WHERE k >= 1";
        String expected=sql.replace("COUNT(k)","COUNT(*)");
        var digest=M.createObjectNode();add(digest.putArray("classes"),"65","fixture 65","1",1,sql);
        var profile=M.createObjectNode().put("url",url).put("user","reader").put("sourceSchema","fixture");
        profile.putObject("samples").putObject("65").put("schema","fixture").put("sha256",hash(sql));
        Path in=run.resolve("cnt-digest.json"),cfg=run.resolve("cnt-profile.json");
        M.writeValue(in.toFile(),digest);M.writeValue(cfg.toFile(),profile);
        for(String phase:List.of("old","new")){
            Path pub=run.resolve(phase+"-cnt.json"),priv=run.resolve(phase+"-cnt-private.json");
            MetadataRewriteParityIT.runWorkload(run,in,cfg,pub,priv,"countstar",
                    phase.equals("old")?old:"target/mysql-plan-advisor-0.1-SNAPSHOT.jar");
            var item=M.readTree(priv.toFile()).at("/items/0");
            assertFalse(item.has("measurement"));
            String reason=item.at("/rewriteSteps/0/reasonCode").asText();
            evidence.put(phase,reason);
            if(phase.equals("old"))assertEquals("RULE_PRECONDITION_NOT_MET",reason);
            else{
                assertEquals("CANDIDATE_GENERATED",reason);
                assertEquals(expected,item.at("/_private/rewriteVersions/0").asText());
                assertEquals("REWRITE_METADATA_ONLY",item.at("/verification/reasonCode").asText());
            }
        }
        var stages=evidence.putArray("counts");
        for(int i=0;i<3;i++){
            if(i==1)admin.execute("INSERT INTO cnt65 VALUES(NULL,NULL,NULL,NULL)");
            if(i==2)admin.execute("INSERT INTO cnt65 VALUES(-1,1,1,'1'),(1,NULL,2,'2'),(1,1,2,'3'),(2147483647,4,5,'4')");
            var original=MetadataRewriteParityIT.rows(c,sql);
            assertEquals(0,original.err());
            assertEquals(expected,sdk.rewriteCountStar(c,sql).candidateSql());
            MetadataRewriteParityIT.check(original,MetadataRewriteParityIT.rows(c,expected),false);
            assertEquals(List.of(List.of(i==2?3L:0L,i==2?2L:0L)),original.data());
            stages.add(((Number)original.data().getFirst().getFirst()).longValue());
        }
        String base="SELECT COUNT(k) AS n FROM cnt65 WHERE ";
        for(String op:List.of("k=1","k>1","k<1","k<=1","1<=k","1>=k","k>=2147483647","k>=1 AND z=1")){
            String before=base+op,after=sdk.rewriteCountStar(c,before).candidateSql();
            assertEquals(before.replace("COUNT(k)","COUNT(*)"),after);
            MetadataRewriteParityIT.check(MetadataRewriteParityIT.rows(c,before),MetadataRewriteParityIT.rows(c,after),false);
        }
        for(String op:List.of("z>=1","k>=1 OR z=1","k>=2147483648","k>=1.2","k <=> 1","k>=?"))
            assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(c,base+op),op);
        for(String col:List.of("u","label"))
            assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(c,"SELECT COUNT("+col+") FROM cnt65 WHERE "+col+">=1"));
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(c,expected));
        admin.execute("CREATE TABLE pair65(a INT NOT NULL,b INT NOT NULL, UNIQUE KEY uq(a,b)) ENGINE=InnoDB");
        admin.execute("INSERT INTO pair65 VALUES(1,1),(1,2)");
        String distinct="SELECT DISTINCT * FROM pair65";
        var unwrapped=sdk.removeDistinctStar(c,distinct);
        var projected=MetadataRewriteParityIT.rows(c,distinct);
        assertEquals(0,projected.err());
        MetadataRewriteParityIT.check(projected,MetadataRewriteParityIT.rows(c,unwrapped.candidateSql()),false);
        for(String query:List.of("SELECT DISTINCT a FROM pair65","SELECT DISTINCT a+1 FROM pair65",
                "SELECT DISTINCT * FROM cnt65","SELECT DISTINCT * FROM pair65 LIMIT 1"))
            assertThrows(IllegalArgumentException.class,()->sdk.removeDistinctStar(c,query));
        evidence.put("baseline",digest64).put("sqlHash",hash(sql)).put("candidateHash",hash(expected));
    }
}
