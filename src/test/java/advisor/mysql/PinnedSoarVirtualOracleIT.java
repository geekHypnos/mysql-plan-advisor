package advisor.mysql;

import advisor.core.*;
import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.MySQLContainer;
import static org.junit.jupiter.api.Assertions.*;

/** Fixed upstream binary, two disposable servers per version. No externally supplied DSN. */
@EnabledIfEnvironmentVariable(named="MPA_SOAR_ORACLE",matches=".+")
class PinnedSoarVirtualOracleIT {
    final ObjectMapper json=new ObjectMapper();
    // Explicit opt-in only: deterministic rebuild of the identical pinned source archive.
    // See benchmarks/business-sql/parity/rebuild-oracle.sh. Never accept a caller-provided hash.
    static final String SHA="archive-c12ae96-go1266".equals(System.getenv("MPA_SOAR_BUILD"))
            ?"2efbeb651897daae038f73f126c28c5a128c5eb1905b6799b3ea3ecc35891d5d"
            :"a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c";
    MySQLContainer<?> db(String version){
        var c=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("local-fixture");
        if(version.equals("8.0.20"))c.withCreateContainerCmdModifier(cmd->cmd.withPlatform("linux/amd64"));return c;
    }
    JsonNode report(Path bin,Path dir,String... options)throws Exception{
        var command=new ArrayList<String>();command.add(bin.toString());command.addAll(List.of(options));command.add("-report-type=json");
        var out=dir.resolve("current.json");
        var p=new ProcessBuilder(command).directory(dir.toFile()).redirectOutput(out.toFile()).redirectError(dir.resolve("stderr.log").toFile()).start();
        if(!p.waitFor(60,TimeUnit.SECONDS)){p.destroyForcibly();fail("SOAR timeout");}
        assertEquals(0,p.exitValue(),"SOAR process");return json.readTree(out.toFile());
    }
    String dsn(String role,MySQLContainer<?> c,String user,String pass){
        return role+"-dsn:\n  addr: "+c.getHost()+":"+c.getMappedPort(3306)+"\n  schema: "+c.getDatabaseName()+"\n  user: "+user+"\n  password: "+pass+"\n  disable: false\n";
    }
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void compareIndexAdviceAfterOrderedDdl(String version)throws Exception{
        Path bin=Path.of(System.getenv("MPA_SOAR_ORACLE")).toRealPath();
        assertEquals(SHA,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(bin))));
        var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","fixed-soar-virtual",version)),"run-").toAbsolutePath();
        String seed="CREATE TABLE probe_t(id INT PRIMARY KEY, state INT NOT NULL)";
        String query="SELECT id FROM probe_t WHERE state=117";
        var ddl=List.of(seed,"ALTER TABLE probe_t ADD INDEX idx_state(state)","DROP INDEX idx_state ON probe_t");
        var local=new ArrayList<Boolean>();for(int i=0;i<3;i++)local.add(!new OrderedIndexProbe(i,query,AnalyzeOptions.DEFAULT).review(ddl).candidates().isEmpty());
        assertEquals(List.of(true,false,true),local);
        var ids=report(bin,dir,"-online-dsn=","-test-dsn=","-query="+query);assertEquals(1,ids.size());
        var selectId=ids.fieldNames().next();
        try(var source=db(version);var scratch=db(version)){
            source.start();scratch.start();
            var cfg=Files.createFile(dir.resolve("oracle.yaml"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try(var c=DriverManager.getConnection(source.getJdbcUrl(),"root",source.getPassword());var s=c.createStatement()){
                s.execute(seed);s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");s.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
                Files.writeString(cfg,dsn("online",source,"reader","fixture-pass")+dsn("test",scratch,"root",scratch.getPassword())+
                        "allow-online-as-test: false\ndrop-test-temporary: true\nsampling: false\nmin-cardinality: 0\n");
                var summary=json.createObjectNode().put("mysql",version).put("jarSha256",WorkloadReleaseIT.jarSha256()).put("soarSha256",SHA);
                var steps=summary.putArray("steps");
                for(int i=0;i<3;i++){
                    String script=String.join("; ",ddl.subList(1,i+1));if(!script.isEmpty())script+="; ";script+=query;
                    var result=report(bin,dir,"-config="+cfg,"-query="+script);
                    var select=result.path(selectId);assertTrue(select.isObject(),"missing select fingerprint");
                    var ddls=new ArrayList<String>();
                    for(var rule:select){
                        assertFalse(rule.path("Item").asText().startsWith("ERR."),rule::toString);
                        if(rule.path("Item").asText().startsWith("IDX."))ddls.add(rule.path("Case").asText());
                    }
                    boolean has=ddls.size()==1 && ddls.getFirst().toLowerCase(Locale.ROOT).replace("`","").strip().matches(
                            "alter\\s+table\\s+(?:fixture\\.)?probe_t\\s+add\\s+(?:index|key)\\s+[a-z0-9_]+\\s*\\(\\s*state\\s*\\)\\s*;?");
                    boolean unexpected=!has&&!ddls.isEmpty();
                    var row=steps.addObject().put("afterStatement",i).put("workloadCandidate",local.get(i)).put("upstreamCandidate",has).put("unexpectedIndexAdvice",unexpected);
                    row.set("upstreamIndexCases",json.valueToTree(ddls));
                    json.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("comparison.json").toFile(),summary);
                    try(var rs=s.executeQuery("SHOW INDEX FROM probe_t")){while(rs.next())assertEquals("PRIMARY",rs.getString("Key_name"));}
                }
                for(var row:steps){assertFalse(row.path("unexpectedIndexAdvice").asBoolean(),row::toString);assertEquals(row.path("workloadCandidate"),row.path("upstreamCandidate"),row::toString);}
                s.execute("ALTER TABLE probe_t ADD INDEX ix(state)");
                verifyBuildErrors(version,dir,bin,cfg);
                try(var rs=s.executeQuery("SHOW CREATE TABLE probe_t")){assertTrue(rs.next());assertFalse(rs.getString(2).contains("FOREIGN KEY"));}
            }finally{Files.deleteIfExists(cfg);}
        }
    }
    private void verifyBuildErrors(String version,Path dir,Path bin,Path cfg)throws Exception{
        String seed="CREATE TABLE probe_t(id INT PRIMARY KEY, state INT NOT NULL, INDEX ix(state))";
        var summary=json.createObjectNode().put("mysql",version).put("fixedSoarSha256",SHA);
        var cases=summary.putArray("cases");
        for(var spec:List.of(
                List.of("ALTER TABLE probe_t ADD FOREIGN KEY (state) REFERENCES missing_parent(id)","ERR.001","1824"),
                List.of("ALTER TABLE probe_t ADD INDEX ix(id)","IDX.001","1061"),
                List.of("ALTER TABLE probe_t ADD COLUMN select INT","ERR.001","1064"))){
            boolean syntaxConflict=spec.get(2).equals("1064");
            if(syntaxConflict){
                var offline=report(bin,dir,"-online-dsn=","-test-dsn=","-query="+spec.get(0));
                assertEquals("ERR.000",offline.elements().next().at("/ERR.000/Item").asText(),offline::toString);
            }
            var rules=report(bin,dir,"-config="+cfg,"-query="+spec.get(0));
            assertEquals(1,rules.size());var emitted=rules.elements().next();var observed=emitted.path(spec.get(1));
            assertEquals(spec.get(1),observed.path("Item").asText(),emitted::toString);
            assertFalse(emitted.has("ERR.000"));if(spec.get(1).equals("IDX.001"))assertFalse(emitted.has("ERR.001"));
            var ddl=dir.resolve("ordered.json");json.writeValue(ddl.toFile(),List.of(seed,spec.get(0)));
            var out=dir.resolve("scratch-"+spec.get(2)+".json");
            var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                    "workload","--digest","src/test/resources/workload/json.fixture.json","--format","json","--ordered-ddl",ddl.toString(),"--ordered-scratch-mysql",version)
                    .redirectOutput(out.toFile()).redirectError(dir.resolve("scratch-stderr.txt").toFile()).start();
            try{assertTrue(proc.waitFor(200,TimeUnit.SECONDS));assertEquals(0,proc.exitValue(),()->out.toString());}
            finally{if(proc.isAlive())proc.destroyForcibly();}
            var probe=json.readTree(out.toFile()).at("/orderedDdl/scratchBuild");
            assertEquals("REMOVED",probe.path("cleanup").asText(),probe::toString);
            assertEquals("EXECUTED_IN_SCRATCH",probe.at("/steps/0/reasonCode").asText(),probe::toString);
            var error=probe.at("/steps/1");assertEquals(spec.get(1),error.path("code").asText(),probe::toString);
            assertEquals(observed.path("Severity").asText(),error.path("severity").asText());
            assertEquals(Integer.parseInt(spec.get(2)),error.path("mysqlErrno").asInt());assertTrue(error.path("observedServerError").asBoolean());
            var row=cases.addObject().put("fixedCode",observed.path("Item").asText()).put("fixedSeverity",observed.path("Severity").asText())
                    .put("cleanup",probe.path("cleanup").asText());row.set("local",error);
            if(syntaxConflict)row.put("fixedOfflineCode","ERR.000").put("fixedOnlineContainsParserCode",emitted.has("ERR.000"));
            json.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("build-errors.json").toFile(),summary);
        }
    }
}
