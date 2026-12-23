package advisor.mysql;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** I12. Only fixture administration touches server logging, confined to disposable source. */
@EnabledIfEnvironmentVariable(named="MPA_SOAR_ORACLE",matches=".+")
class UniqueSamplingParityIT {
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void shortcutAndRealProbeCount(String version)throws Exception{
        var helper=new PinnedSoarVirtualOracleIT();var json=helper.json;
        Path bin=Path.of(System.getenv("MPA_SOAR_ORACLE")).toRealPath();
        assertEquals(PinnedSoarVirtualOracleIT.SHA,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(bin))));
        var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","unique-sampling",version)),"run-").toAbsolutePath();
        var result=json.createObjectNode().put("mysql",version).put("jarSha256",WorkloadReleaseIT.jarSha256()).put("soarSha256",PinnedSoarVirtualOracleIT.SHA);
        var cases=result.putArray("cases");var source=helper.db(version);var scratch=helper.db(version);
        try(source;scratch){
            // SOAR derives its budget from SHOW TABLE STATUS immediately after
            // populating a fresh scratch table. A cached zero gives 100% instead.
            // Only the disposable oracle server needs fresh in-memory statistics.
            scratch.withCommand("--information-schema-stats-expiry=0", "--innodb-stats-persistent=OFF");
            source.start();scratch.start();
            var cfg=Files.createFile(dir.resolve("oracle.yaml"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try(var admin=DriverManager.getConnection(source.getJdbcUrl(),"root",source.getPassword());var s=admin.createStatement()){
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");s.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
                var profile=json.createObjectNode().put("url","jdbc:mysql://"+source.getHost()+":"+source.getMappedPort(3306)+"/fixture").put("user","reader").put("sourceSchema","fixture");
                var samples=profile.putObject("samples");var digest=json.createObjectNode();var classes=digest.putArray("classes");
                Files.writeString(cfg,helper.dsn("online",source,"reader","fixture-pass")+helper.dsn("test",scratch,"root",scratch.getPassword())+
                    "allow-online-as-test: false\ndrop-test-temporary: true\nsampling: false\nmin-cardinality: 0\n");
                int id=0;
                for(var spec:List.of(List.of("ipk","k INT PRIMARY KEY,p INT","(1,1),(2,1),(3,2),(4,2)"),
                    List.of("iuk","k INT NOT NULL UNIQUE,p INT","(1,1),(2,1),(3,2),(4,2)"),
                    List.of("inul","k INT UNIQUE,p INT","(1,1),(2,1),(NULL,2),(NULL,2)"),
                    List.of("ipair","k INT NOT NULL,p INT NOT NULL,UNIQUE(k,p)","(1,1),(1,2),(2,1),(2,2)"))){
                    String table=spec.get(0),sql="SELECT p FROM "+table+" WHERE k=1",key=Integer.toString(++id);
                    s.execute("CREATE TABLE "+table+"("+spec.get(1)+") ENGINE=InnoDB");s.execute("INSERT INTO "+table+" VALUES "+spec.get(2));
                    WorkloadReleaseIT.add(classes,key,"fixture "+table,"1",1,sql);
                    samples.putObject(key).put("schema","fixture").put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
                    var debug=dir.resolve("debug-"+table+".log");
                    try{
                        var rules=helper.report(bin,dir,"-config="+cfg,"-log-level=7","-log-output="+debug,"-query="+sql);
                        assertEquals(1,rules.size());for(var r:rules.elements().next())assertFalse(r.path("Item").asText().startsWith("ERR."),r::toString);
                        var log=Files.readString(debug);
                        boolean shortcut=log.contains("column 'k' is PK or UK, no need to calculate cardinality.");
                        boolean probed=log.contains("ColumnCardinality, ShowTableStatus check `"+table+"` status Rows");
                        assertEquals(!table.equals("ipair"),shortcut,table);
                        assertEquals(table.equals("ipair"),probed,table);
                        cases.addObject().put("table",table).put("checksum",key).put("fixedUniqueShortcut",shortcut).put("fixedEnteredCardinalityRoutine",probed);
                    }finally{Files.deleteIfExists(debug);}
                }
                var input=dir.resolve("digest.json");var target=dir.resolve("target.json");
                json.writeValue(input.toFile(),digest);json.writeValue(target.toFile(),profile);
                for(boolean compat:List.of(false,true)){
                var out=dir.resolve("workload-"+compat+".json");
                s.execute("TRUNCATE TABLE mysql.general_log");
                s.execute("SET GLOBAL log_output='TABLE'");s.execute("SET GLOBAL general_log=ON");
                try{
                    var args=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                        "workload","--mode","analyze","--soar-index-advice","--soar-index-sample-rows","8","--isolated-readonly","--password-stdin",
                        "--target-profile",target.toString(),"--digest",input.toString(),"--format","json"));
                    if(compat)args.add("--soar-index-fixed-unique");
                    var proc=new ProcessBuilder(args).redirectOutput(out.toFile()).redirectError(dir.resolve("stderr.txt").toFile()).start();
                    try{try(var w=proc.getOutputStream()){w.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}assertTrue(proc.waitFor(100,TimeUnit.SECONDS));assertEquals(0,proc.exitValue());}
                    finally{if(proc.isAlive())proc.destroyForcibly();}
                }finally{s.execute("SET GLOBAL general_log=OFF");}
                var report=json.readTree(out.toFile());
                var submitted=new ArrayList<String>();
                try(var r=s.executeQuery("SELECT argument FROM mysql.general_log WHERE command_type='Query' AND user_host LIKE 'reader%' AND argument LIKE 'SELECT /*+ MAX_EXECUTION_TIME(1000) */ COUNT(%)%'")){
                    while(r.next())submitted.add(r.getString(1));
                }
                assertEquals(compat?1:2,submitted.size(),submitted::toString);
                for(var entry:cases){
                    String table=entry.path("table").asText(),key=entry.path("checksum").asText();
                    var sample=java.util.stream.StreamSupport.stream(report.path("items").spliterator(),false).filter(i->key.equals(i.path("checksum").asText()))
                           .findFirst().orElseThrow().path("indexSample");
                    int probes=(int)submitted.stream().filter(q->q.contains("`"+table+"` LIMIT 9")).count();
                    boolean unique=table.equals("ipk")||table.equals("iuk");
                    boolean assumed=compat && table.equals("inul");
                    assertEquals(unique||assumed?0:1,probes,table);assertEquals(probes,sample.path("aggregateRequests").asInt(-1));
                    assertEquals(unique?1:0,sample.path("uniqueColumns").size(),sample::toString);assertEquals(probes,sample.path("counts").size());
                    if(!unique&&!assumed){assertEquals(4,sample.at("/counts/0/rows").asInt());assertEquals(2,sample.at("/counts/0/distinctNonNull").asInt());}
                    else if(unique)assertEquals("k",sample.at("/uniqueColumns/0/column").asText());
                    assertEquals(assumed?1:0,sample.path("fixedPolicyAssumptions").size());
                    if(assumed){
                        assertFalse(sample.at("/fixedPolicyAssumptions/0/measured").asBoolean(true));
                        assertEquals(100,sample.at("/fixedPolicyAssumptions/0/rankingPercent").asInt());
                    }
                    var row=((com.fasterxml.jackson.databind.node.ObjectNode)entry).putObject(compat?"explicitFixedPolicy":"defaultPolicy");
                    row.set("assumptions",sample.path("fixedPolicyAssumptions"));
                    row.put("serverObservedAggregateQueries",probes).put("reportedAggregateRequests",sample.path("aggregateRequests").asInt());
                    row.set("counts",sample.path("counts"));row.set("uniqueColumns",sample.path("uniqueColumns"));
                }
                }
                // Only the pinned oracle copies five synthetic rows to its disposable scratch server.
                s.execute("CREATE TABLE over_budget(id INT PRIMARY KEY,a INT,b INT) ENGINE=InnoDB");
                s.execute("INSERT INTO over_budget VALUES(1,1,1),(2,1,2),(3,2,3),(4,NULL,4),(5,3,5)");
                var references=result.putArray("fixedRowBudget");
                for(int cap:List.of(4,5))for(int minimum:List.of(50,51)){
                    var rules=helper.report(bin,dir,"-config="+cfg,"-sampling=true","-sampling-condition=LIMIT 6",
                            "-max-total-rows="+cap,"-min-cardinality="+minimum,"-query=SELECT id FROM over_budget WHERE a=1");
                    assertEquals(1,rules.size());
                    var hits=new ArrayList<String>();
                    for(var rule:rules.elements().next()){
                        String code=rule.path("Item").asText();
                        assertFalse(code.startsWith("ERR."),code);
                        if(code.startsWith("IDX.")){
                            assertTrue(rule.path("Case").asText().contains("idx_a"),rule::toString);
                            hits.add(rule.path("Content").asText());
                        }
                    }
                    int percent=cap==4?50:60;
                    assertEquals(minimum>percent?0:1,hits.size(),hits::toString);
                    var reference=references.addObject().put("rows",5).put("maxTotalRows",cap).put("minimum",minimum)
                        .put("suggested",!hits.isEmpty());
                    if(!hits.isEmpty()){
                        assertTrue(hits.getFirst().contains(percent+".00%"),hits::toString);
                        reference.put("displayPercent",percent);
                    }
                }
                json.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("evidence.json").toFile(),result);
            }finally{Files.deleteIfExists(cfg);}
        }
    }
}
