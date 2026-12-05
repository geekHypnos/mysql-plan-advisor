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
                    "target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--mode","compare","--isolated-readonly","--password-stdin",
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
                Files.writeString(run.resolve("server.txt"),version+"\n");
            }
        }
    }
}
