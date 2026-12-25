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

/** Runs the packaged program, not an SDK shortcut. All data/credentials are disposable. */
class WorkloadReleaseIT {
    static final ObjectMapper M=new ObjectMapper();
    static final Path SAMPLE=Path.of("benchmarks/business-sql/public-cases/percona/grouped-year.sql");
    static String jarSha256()throws IOException,java.security.NoSuchAlgorithmException{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(Path.of("target/mysql-plan-advisor-0.1-SNAPSHOT.jar"))));
    }
    static void add(ArrayNode rows,String id,String fp,String sum,int calls,String sql){
        var c=rows.addObject().put("attribute","fingerprint").put("checksum",id).put("fingerprint",fp).put("query_count",calls);
        c.putObject("metrics").putObject("Query_time").put("sum",sum);
        if(sql!=null)c.putObject("example").put("query",sql).put("as_select","SELECT workload_sentinel_not_an_instruction");
    }
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void packagedWorkload(String version)throws Exception{
        boolean old=version.endsWith(".20");var image=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("local-fixture");
        if(old)image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        try(image){
            image.start();
            Path dir=Files.createDirectories(Path.of("target","workload-evidence",version));
            Path run=Files.createTempDirectory(dir,"run-");
            String url="jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture";
            String sql=Files.readString(SAMPLE).strip();
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var s=admin.createStatement()){
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                s.execute("CREATE TABLE trips(id INT PRIMARY KEY,route_code VARCHAR(8),trip_day DATE,KEY ix_day(trip_day)) ENGINE=InnoDB");
                s.execute("INSERT INTO trips VALUES(1,NULL,'2021-01-01'),(2,'A','2021-12-31'),(3,'A','2021-01-02'),(4,'A','2022-01-01'),(5,'B',NULL)");
                s.execute("CREATE TABLE tasks(flag INT)");s.execute("INSERT INTO tasks VALUES(0)");
                s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
                for(String scope:List.of("fixture.*","performance_schema.threads","performance_schema.events_statements_history"))
                    s.execute("GRANT SELECT ON "+scope+" TO 'reader'@'%'");
                s.execute("UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME IN ('events_statements_current','events_statements_history')");
                var input=M.createObjectNode();var rows=input.putArray("classes");
                add(rows,"AA","update tasks set flag=?","60",100,"UPDATE tasks SET flag=1");
                add(rows,"BB","select route_code, count(*) from trips where year(trip_day)=? group by route_code","40",2,sql);
                add(rows,"CC","select a from t where x=?","3",1,null);
                var digest=run.resolve("digest.json");M.writeValue(digest.toFile(),input);
                var profile=M.createObjectNode().put("url",url).put("user","reader").put("sourceSchema","fixture");
                profile.putObject("samples").putObject("BB").put("schema","fixture").put("sha256",HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
                var cfg=run.resolve("profile.json");M.writeValue(cfg.toFile(),profile);
                var stdout=run.resolve("report.json");var privateFile=run.resolve("complete.json");
                var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar",
                    "target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--mode","compare","--soar-profile","--isolated-readonly","--password-stdin",
                    "--target-profile",cfg.toString(),"--digest",digest.toString(),"--include-sql","--private-report",privateFile.toString(),"--format","json")
                    .redirectOutput(stdout.toFile()).redirectError(run.resolve("stderr.txt").toFile()).start();
                try{
                    try(var w=proc.getOutputStream()){w.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
                    assertTrue(proc.waitFor(150,TimeUnit.SECONDS));assertEquals(0,proc.exitValue(),()->stdout.toString());
                }finally{if(proc.isAlive())proc.destroyForcibly();}
                var report=M.readTree(stdout.toFile());var publicSql=report.at("/items/1");
                assertEquals("AA",report.at("/items/0/checksum").asText());assertTrue(report.at("/items/0/findings").toString().contains("CLA.015"));
                assertEquals("NO_SAMPLE",report.at("/items/2/verification/reasonCode").asText());
                assertFalse(publicSql.has("_private"));assertFalse(publicSql.toString().contains("2021-01-01"));assertTrue(publicSql.at("/measurement/equalResults").asBoolean());
                assertEquals("CAPTURED",publicSql.at("/profiling/reasonCode").asText(),publicSql::toString);
                assertTrue(publicSql.at("/profiling/stages").size()>0);
                counterFields(publicSql.required("measurement"));
                assertEquals(8,publicSql.at("/measurement/measuredPairs").asInt());assertEquals(2,publicSql.at("/measurement/resultGroups").asInt());
                for(String side:List.of("before","after")){
                    var m=publicSql.at("/measurement/"+side);assertTrue(m.path("accessPlan").get(0).has("path"));
                    assertEquals(8,m.path("rounds").size());if(!old){
                        assertTrue(m.path("rowsExaminedMedian").isNumber());assertTrue(m.path("serverMsMedian").doubleValue()>0);
                    }
                }
                var privateSql=M.readTree(privateFile.toFile()).at("/items/1/_private");
                assertTrue(privateSql.path("afterFullPlan").has("query_block"));
                String rewritten=privateSql.at("/candidateSql/0").asText();assertTrue(rewritten.contains("2022-01-01"));
                for(String side:List.of(sql,rewritten)){
                    var bag=new HashMap<String,Integer>();try(var r=s.executeQuery(side)){while(r.next())bag.put(r.getString(1),r.getInt(2));}
                    assertEquals(2,bag.size());assertEquals(1,bag.get(null));assertEquals(2,bag.get("A"));
                }
                // Independent session and SQL, no call into the advisor's sampling implementation.
                // A deterministic fixture permits checking rows, not demanding identical elapsed time.
                try(var independent=DriverManager.getConnection(url,"reader","fixture-pass");var check=independent.createStatement()){
                    var observed=M.createArrayNode();
                    for(var side:List.of("before","after")){
                        var reported=publicSql.at("/measurement/"+side);
                        if(!reported.path("rowsExaminedMedian").isNumber()){
                            assertTrue(old);
                            assertTrue(reported.path("rounds").findValuesAsText("reasonCode").stream().anyMatch(v->!v.isBlank()&&!v.equals("null")));
                            continue;
                        }
                        String query=side.equals("before")?sql:rewritten;
                        long thread;
                        try(var r=check.executeQuery("SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID()")){
                            assertTrue(r.next());thread=r.getLong(1);
                        }
                        try(var groups=check.executeQuery(query)){while(groups.next())groups.getString(1);}
                        try(var r=check.executeQuery("SELECT SQL_TEXT, ROWS_EXAMINED, TIMER_WAIT FROM performance_schema.events_statements_history WHERE THREAD_ID="
                                +thread+" ORDER BY EVENT_ID DESC LIMIT 1")){
                            assertTrue(r.next());assertEquals(query,r.getString(1));
                            assertEquals(reported.path("rowsExaminedMedian").asDouble(),r.getDouble(2));assertFalse(r.wasNull());
                            assertTrue(r.getLong(3)>0);
                            observed.addObject().put("side",side).put("rowsExamined",r.getLong(2)).put("serverMs",r.getLong(3)/1_000_000_000.0);
                        }
                    }
                    M.writeValue(run.resolve("independent-counters.json").toFile(),observed);
                }
                try(var r=s.executeQuery("SELECT flag FROM tasks")){assertTrue(r.next());assertEquals(0,r.getInt(1));}
                indexSummary(run,profile.deepCopy());
                explicitCompare(run,profile,s,old);
                directGroupControl(run,s);
                collationFailure(run,profile,s);
                s.execute("REVOKE SELECT ON performance_schema.events_statements_history FROM 'reader'@'%'");
                missingCounters(run,cfg,digest,false);
                missingCounters(run,run.resolve("explicit-target.json"),run.resolve("explicit-input.json"),true);
                Files.writeString(run.resolve("server.txt"),version+"\n");
            }
        }
    }
    private static void indexSummary(Path run,ObjectNode profile)throws Exception{
        var samples=profile.putObject("samples");
        var input=M.createObjectNode();
        var rows=input.putArray("classes");
        var queries=List.of("SELECT x.id FROM trips x WHERE x.route_code='A'",
                "SELECT y.trip_day FROM trips y WHERE y.route_code='B'",
                "SELECT id FROM trips WHERE trip_day='2021-01-01'");
        for(int i=0;i<queries.size();i++){
            String id="F"+i,sql=queries.get(i);
            add(rows,id,"select field"+i+" from trips where col=?",List.of("70","20","10").get(i),1,sql);
            samples.putObject(id).put("schema","fixture").put("sha256",HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
        }
        var cfg=run.resolve("summary-target.json");var file=run.resolve("summary-input.json");
        M.writeValue(cfg.toFile(),profile);M.writeValue(file.toFile(),input);
        for(String format:List.of("json","text")){
            var out=run.resolve("summary."+format);
            var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar",
                    "target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--mode","analyze","--soar-index-advice",
                    "--index-summary","--isolated-readonly","--password-stdin","--target-profile",cfg.toString(),
                    "--digest",file.toString(),"--format",format).redirectOutput(out.toFile())
                    .redirectError(run.resolve("summary-"+format+".err").toFile()).start();
            try{
                try(var in=proc.getOutputStream()){in.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
                assertTrue(proc.waitFor(60,TimeUnit.SECONDS));assertEquals(0,proc.exitValue());
            }finally{if(proc.isAlive())proc.destroyForcibly();}
            String text=Files.readString(out);
            assertFalse(text.contains("fixture-pass") || text.contains("2021-01-01"));
            if(format.equals("text")){
                assertTrue(text.contains("K1 [NEEDS_TEST]") && text.contains("K2 [EXISTING_PREFIX_COVERS]"));
                continue;
            }
            var report=M.readTree(text);var summary=report.path("indexSummary");
            assertEquals(2,summary.path("groups").size(),summary::toString);
            assertEquals(90,summary.at("/groups/0/totalSeconds").asInt());
            assertEquals(90,summary.at("/needsTestCoverage/secondsPct").asInt());
            assertEquals(2,summary.at("/groups/0/sources").size());
            for(var src:summary.at("/groups/0/sources"))
                assertEquals("ADD_INDEX",report.at(src.path("evidenceRef").asText()).path("type").asText());
            assertEquals("EXISTING_PREFIX_COVERS",summary.at("/groups/1/status").asText());
        }
    }

    private static void counterFields(JsonNode m){
        assertEquals("performance_schema.events_statements_history",m.required("counterSource").asText());
        assertEquals("STATEMENT",m.required("counterScope").asText());
        assertEquals("ALTERNATING_OPTIMIZED_FIRST",m.required("pairOrder").asText());
        assertEquals("ROWS_EXAMINED",m.at("/metrics/rowsExamined/column").asText());
        assertEquals("rows/statement",m.at("/metrics/rowsExamined/unit").asText());
        assertEquals("TIMER_WAIT",m.at("/metrics/serverMs/column").asText());
        assertEquals("ps",m.at("/metrics/serverMs/sourceUnit").asText());
        assertEquals("ms/statement",m.at("/metrics/serverMs/unit").asText());
        for(String name:List.of("before","after")){
            var side=m.required(name);var counters=side.required("counters");
            if(side.hasNonNull("rowsExaminedMedian") && side.hasNonNull("serverMsMedian")){
                assertEquals("COMPLETE",counters.required("status").asText());
                assertEquals(8,counters.required("rowsExaminedSamples").asInt());
                assertEquals(8,counters.required("serverMsSamples").asInt());
                assertTrue(counters.required("reasons").isEmpty());
            }
        }
    }
    private static void missingCounters(Path run,Path cfg,Path digest,boolean explicit)throws Exception{
        var cmd=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar",
                "target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--mode","compare","--isolated-readonly","--password-stdin",
                "--target-profile",cfg.toString(),"--digest",digest.toString(),"--format","json"));
        if(explicit)cmd.addAll(List.of("--soar-rewrite","or2in"));
        String name=explicit?"denied-explicit":"denied-year";
        var output=run.resolve(name+".json");
        var proc=new ProcessBuilder(cmd).redirectOutput(output.toFile()).redirectError(run.resolve(name+".err").toFile()).start();
        try{
            try(var w=proc.getOutputStream()){w.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
            assertTrue(proc.waitFor(90,TimeUnit.SECONDS));assertEquals(0,proc.exitValue());
        }finally{if(proc.isAlive())proc.destroyForcibly();}
        var report=M.readTree(output.toFile());
        assertEquals(1,report.at("/coverage/resultCompared").asInt(-1));
        assertEquals(0,report.at("/coverage/equalWithCompleteCounters").asInt(-1));
        var item=report.at(explicit?"/items/0":"/items/1");
        assertEquals("INCOMPLETE_COUNTERS",item.at("/verification/reasonCode").asText());
        assertTrue(item.at("/verification/explanation").asText().contains("无权"));
        var m=item.required("measurement");counterFields(m);
        assertTrue(m.required("equalResults").asBoolean());assertTrue(m.required("measuredSpeedup").isNull());
        for(String k:List.of("rowsExamined","rowsExaminedPct","serverMs","serverMsPct"))
            assertTrue(m.required("changeAfterMinusBefore").required(k).isNull());
        for(String k:List.of("before","after")){
            var side=m.required(k);
            assertFalse(side.required("accessPlan").isEmpty());
            assertTrue(side.required("rowsExaminedMedian").isNull() && side.required("serverMsMedian").isNull());
            assertEquals("UNAVAILABLE",side.at("/counters/status").asText());
            assertEquals(0,side.at("/counters/rowsExaminedSamples").asInt(-1));
            assertEquals(0,side.at("/counters/serverMsSamples").asInt(-1));
            assertEquals("COUNTERS_PERMISSION_DENIED",side.at("/counters/reasons/0").asText());
            assertEquals(8,side.required("rounds").size());
            for(var round:side.get("rounds")){
                assertTrue(round.required("rowsExamined").isNull() && round.required("serverMs").isNull());
                assertEquals("COUNTERS_PERMISSION_DENIED",round.required("reasonCode").asText());
            }
        }
    }
    private static void collationFailure(Path run,ObjectNode profile,Statement admin)throws Exception{
        admin.execute("CREATE TABLE domain_pair(a VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci,"+
                "b VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci)");
        String sql="SELECT a FROM domain_pair WHERE a=b";
        assertEquals(1267,assertThrows(SQLException.class,()->admin.executeQuery("EXPLAIN FORMAT=JSON "+sql)).getErrorCode());
        var d=M.createObjectNode();add(d.putArray("classes"),"CD","select a from domain_pair where a=b","1",1,sql);
        profile.withObjectProperty("samples").putObject("CD").put("schema","fixture").put("sha256",HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
        var pf=run.resolve("collation-target.json");var digest=run.resolve("collation-input.json");var pub=run.resolve("collation-report.json");
        M.writeValue(pf.toFile(),profile);M.writeValue(digest.toFile(),d);
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar",
                "target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--mode","analyze","--soar-rule-policy",
                "--isolated-readonly","--password-stdin","--target-profile",pf.toString(),"--digest",digest.toString(),"--format","json")
                .redirectOutput(pub.toFile()).redirectError(run.resolve("collation-stderr.log").toFile()).start();
        try{
            try(var w=process.getOutputStream()){w.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
            assertTrue(process.waitFor(45,TimeUnit.SECONDS));assertEquals(1,process.exitValue());
        }finally{if(process.isAlive())process.destroyForcibly();}
        var row=M.readTree(pub.toFile()).at("/items/0");
        assertEquals(1267,row.at("/diagnosis/mysqlErrno").asInt());
        var finding=java.util.stream.StreamSupport.stream(row.path("findings").spliterator(),false)
                .filter(f->"ARG.003".equals(f.path("code").asText())).findFirst().orElseThrow();
        assertTrue(finding.path("locations").findValuesAsText("value").containsAll(List.of("utf8mb4_general_ci","utf8mb4_unicode_ci")));
        assertFalse(row.has("originalPlan"));assertFalse(row.has("measurement"));
    }

    private static void directGroupControl(Path run,Statement admin)throws Exception{
        String sql="SELECT count(*) FROM probe_rows WHERE 0=1 GROUP BY 'constant'";
        var input=M.createObjectNode();add(input.putArray("classes"),"AC","select count(*) from probe_rows where ?=? group by ?","1",1,sql);
        var digest=run.resolve("direct-input.json");M.writeValue(digest.toFile(),input);
        var priv=run.resolve("direct-private.json");var pub=run.resolve("direct-public.json");
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                "workload","--direct-groupbyconst","--digest",digest.toString(),"--include-sql","--private-report",priv.toString(),"--format","json")
                .redirectOutput(pub.toFile()).redirectError(run.resolve("direct-stderr.log").toFile()).start();
        try{assertTrue(process.waitFor(45,TimeUnit.SECONDS));assertEquals(0,process.exitValue());}finally{if(process.isAlive())process.destroyForcibly();}
        var item=M.readTree(pub.toFile()).at("/items/0");assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/directGroupByConst/reasonCode").asText());
        assertEquals("OFFLINE_MODE",item.at("/verification/reasonCode").asText());assertFalse(item.at("/directGroupByConst/executable").asBoolean(true));
        String preview=M.readTree(priv.toFile()).at("/items/0/_private/directGroupByConstSql").asText();
        assertEquals("SELECT count(*) FROM probe_rows WHERE 0=1",preview);
        // Independent test admin only: the compatibility function changes cardinality on empty input.
        try(var rows=admin.executeQuery(sql)){assertFalse(rows.next());}
        try(var rows=admin.executeQuery(preview)){assertTrue(rows.next());assertEquals(0,rows.getLong(1));assertFalse(rows.next());}
    }

    private static void explicitCompare(Path run,ObjectNode profile,Statement admin,boolean old)throws Exception{
        admin.execute("CREATE TABLE probe_rows(bucket INT,label VARCHAR(10),score INT,INDEX idx_bucket(bucket)) ENGINE=InnoDB");
        admin.execute("INSERT INTO probe_rows VALUES(4711,NULL,3),(4712,NULL,3),(4711,'',3),(4713,'other',4)");
        String sql="SELECT label,score FROM probe_rows WHERE bucket=4711 OR bucket=4712";
        var d=M.createObjectNode();add(d.putArray("classes"),"EF","select label,score from probe_rows where bucket=? or bucket=?","1",1,sql);
        profile.withObjectProperty("samples").putObject("EF").put("schema","fixture").put("sha256",HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
        var pf=run.resolve("explicit-target.json");var digest=run.resolve("explicit-input.json");M.writeValue(pf.toFile(),profile);M.writeValue(digest.toFile(),d);
        var pub=run.resolve("explicit-public.json");var priv=run.resolve("explicit-private.json");
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                "workload","--mode","compare","--soar-rewrite","or2in","--isolated-readonly","--password-stdin","--target-profile",pf.toString(),
                "--digest",digest.toString(),"--include-sql","--private-report",priv.toString(),"--format","json").redirectOutput(pub.toFile())
                .redirectError(run.resolve("explicit-stderr.log").toFile()).start();
        try{
            try(var w=process.getOutputStream()){w.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
            assertTrue(process.waitFor(90,TimeUnit.SECONDS));assertEquals(0,process.exitValue());
        }finally{if(process.isAlive())process.destroyForcibly();}
        var item=M.readTree(pub.toFile()).at("/items/0");var m=item.path("measurement");
        counterFields(m);
        assertEquals(3,m.path("resultRows").asInt(),item::toString);assertTrue(m.path("equalResults").asBoolean());assertEquals(8,m.path("measuredPairs").asInt());
        int idx=item.path("candidates").size()-1;assertEquals("$.items[0].candidates["+idx+"]",m.path("candidatePath").asText());
        assertEquals("or2in",item.path("candidates").get(idx).path("ruleCode").asText());
        WorkloadPrivacyTest.assertNoProbeLiteral(item);assertFalse(m.has("resultGroups"));
        var privateItem=M.readTree(priv.toFile()).at("/items/0/_private");String after=privateItem.path("candidateSql").get(idx).textValue();
        assertTrue(after.toUpperCase(Locale.ROOT).contains(" IN "));
        for(String side:List.of("before","after")){
            assertTrue(privateItem.path(side+"FullPlan").has("query_block"));var obs=m.path(side);
            assertTrue(obs.at("/accessPlan/0/path").isTextual());assertEquals(8,obs.path("rounds").size());
            String tested=side.equals("before")?sql:after;var independent=new HashMap<String,Integer>();
            try(var r=admin.executeQuery(tested)){while(r.next()){assertEquals(3,r.getInt(2));independent.merge(r.getString(1),1,Integer::sum);}}
            assertEquals(2,independent.size());assertEquals(2,independent.get(null));assertEquals(1,independent.get(""));
            if(obs.path("rowsExaminedMedian").isNumber()){
                try(var r=admin.executeQuery("SELECT SQL_TEXT,ROWS_EXAMINED,TIMER_WAIT FROM performance_schema.events_statements_history WHERE THREAD_ID=(SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID()) ORDER BY EVENT_ID DESC LIMIT 1")){
                    assertTrue(r.next());assertEquals(tested,r.getString(1));assertEquals(r.getLong(2),obs.path("rowsExaminedMedian").asLong());assertTrue(r.getLong(3)>0);
                }
            }else assertTrue(old);
        }
    }

}
