package advisor.mysql;

import static advisor.mysql.MetadataRewriteParityIT.*;
import static advisor.mysql.WorkloadReleaseIT.M;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Three-way comparison on one stable, SELECT-only snapshot. No production execution path. */
class SelectEffectsIT {
    static final Path JAR=Path.of("target/mysql-plan-advisor-0.1-SNAPSHOT.jar");
    static final Path FIXTURE=Path.of("src/test/resources/fixtures/soar-select-effects.json");
    static final Set<String> NOOPS=Set.of("innull","or2union","join2sub");

    static String hash(Path path)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }
    static Map<Integer,JsonNode> previews(Path dir,JsonNode cases)throws Exception{
        var byRule=new LinkedHashMap<String,List<JsonNode>>();
        for(var c:cases)byRule.computeIfAbsent(c.get("rule").asText(),unused->new ArrayList<>()).add(c);
        assertEquals(8,byRule.size());
        var out=new HashMap<Integer,JsonNode>();
        for(var entry:byRule.entrySet()){
            String rule=entry.getKey();
            var input=M.createObjectNode();var classes=input.putArray("classes");
            for(var c:entry.getValue()){
                String id=c.get("id").asText();
                WorkloadReleaseIT.add(classes,id,"select fixture "+id,"1",1,c.get("sql").asText());
            }
            Path digest=dir.resolve(rule+"-digest.json"),full=dir.resolve(rule+"-private.json"),pub=dir.resolve(rule+"-public.json");
            M.writeValue(digest.toFile(),input);
            var args=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    "-jar",JAR.toString(),"workload","--digest",digest.toString(),"--format","json",
                    "--soar-rewrite",rule,"--include-sql","--private-report",full.toString()));
            if(Set.of("unionall","orderbynull").contains(rule))args.addAll(List.of("--accept-soar-semantics",rule));
            var proc=new ProcessBuilder(args).redirectOutput(pub.toFile()).redirectError(dir.resolve(rule+".err").toFile()).start();
            try{assertTrue(proc.waitFor(45,TimeUnit.SECONDS));assertEquals(0,proc.exitValue(),rule);}
            finally{if(proc.isAlive())proc.destroyForcibly();}
            assertFalse(Files.readString(pub).contains("_private"));
            for(var item:M.readTree(full.toFile()).get("items")){
                assertEquals("OFFLINE_MODE",item.at("/verification/reasonCode").asText());
                assertEquals(rule,item.at("/rewriteSteps/0/rule").asText());
                assertNull(out.put(Integer.parseInt(item.get("checksum").asText()),item));
            }
        }
        assertEquals(cases.size(),out.size());
        return out;
    }

    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void selectEffects(String version)throws Exception{
        var refs=M.readTree(FIXTURE.toFile());
        assertEquals("a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c",refs.get("soarSha256").asText());
        var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","select-effects",version)),"run-");
        String build=hash(JAR);
        var labelsPath=Path.of("benchmarks/business-sql/parity/direct/format-labels.json");
        assertEquals("8b631bb22d522405a58b53f98c3747f80e16de821caf5e6a1855ba653558e9e4",hash(labelsPath));
        var labels=M.readTree(labelsPath.toFile());
        var all=M.createArrayNode();refs.required("cases").forEach(all::add);labels.forEach(all::add);
        var items=previews(dir,all);
        var report=M.createObjectNode().put("mysql",version).put("jarSha256",build).put("fixtureSha256",hash(FIXTURE))
                .put("soarSha256",refs.get("soarSha256").asText());
        var evidence=report.putArray("cases");
        var image=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("fixture-local");
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(cmd->cmd.withPlatform("linux/amd64"));
        try(image){
            image.start();
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var st=admin.createStatement()){
                st.execute("CREATE TABLE t(id INT PRIMARY KEY,a INT,b INT) ENGINE=InnoDB");
                st.execute("CREATE TABLE u LIKE t");
                st.execute("INSERT INTO t VALUES(1,1,3),(2,1,4),(3,2,3),(4,NULL,3),(5,3,NULL),(6,3,4),(7,2,5)");
                st.execute("INSERT INTO u VALUES(11,1,3),(12,1,4),(13,2,4),(14,NULL,3),(15,4,4)");
                st.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
                st.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
            }
            try(var reader=DriverManager.getConnection(image.getJdbcUrl(),"reader","fixture-pass");var st=reader.createStatement()){
                try(var rs=st.executeQuery("SELECT VERSION(),@@sql_mode,@@character_set_connection,@@collation_connection")){
                    assertTrue(rs.next());assertEquals(version,rs.getString(1));
                    report.put("sqlMode",rs.getString(2)).put("charset",rs.getString(3)).put("collation",rs.getString(4));
                }
                reader.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                reader.setAutoCommit(false);
                st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
                for(var c:refs.get("cases")){
                    int id=c.get("id").asInt();
                    var item=items.remove(id);assertNotNull(item);
                    String rule=c.get("rule").asText(),sql=c.get("sql").asText(),fixed=c.get("fixed").asText();
                    boolean changed=c.get("expectCandidate").asBoolean(),ordered=c.get("ordered").asBoolean();
                    var candidates=item.at("/_private/candidateSql");
                    assertEquals(changed?1:0,candidates.size(),sql);
                    String reason=item.at("/rewriteSteps/0/reasonCode").asText();
                    assertEquals(changed?"CANDIDATE_GENERATED":NOOPS.contains(rule)?"UPSTREAM_NO_OP":"RULE_PRECONDITION_NOT_MET",reason,sql);
                    String local=changed?candidates.get(0).asText():sql;
                    if(NOOPS.contains(rule))assertEquals(sql,fixed);
                    if(changed && Set.of("unionall","orderbynull").contains(rule)){
                        assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/candidates/0/kind").asText());
                        assertFalse(item.at("/candidates/0/executableDisplay").asBoolean(true));
                    }
                    for(String q:List.of(sql,fixed,local))assertTrue(q.regionMatches(true,0,"SELECT ",0,7),q);
                    Result original=rows(reader,sql),reference=rows(reader,fixed),actual=rows(reader,local);
                    assertEquals(0,original.err(),sql);assertEquals(0,reference.err(),fixed);
                    assertEquals(c.get("originalRows").asInt(),original.data().size(),sql);
                    check(reference,actual,ordered);
                    boolean multiplicityChange=rule.equals("unionall")&&changed;
                    if(multiplicityChange){
                        assertEquals(original.labels(),actual.labels());assertEquals(original.types(),actual.types());
                        assertEquals(12,actual.data().size());
                        assertEquals(new HashSet<>(original.data()),new HashSet<>(actual.data()));
                        assertEquals(2,actual.data().stream().filter(r->r.getFirst()==null).count());
                    }else check(original,actual,ordered);
                    var row=evidence.addObject().put("id",id).put("rule",rule).put("reason",reason)
                            .put("ordered",ordered).put("matchesFixed",true).put("originalRows",original.data().size())
                            .put("outputRows",actual.data().size()).put("nullRows",actual.data().stream().filter(r->r.contains(null)).count())
                            .put("outcome",multiplicityChange?"DUPLICATES_PRESERVED_NOT_EQUIVALENT":"SAME_LABELS_TYPES_AND_ROWS");
                    if(changed)row.put("candidate",local);
                    row.set("labels",M.valueToTree(actual.labels()));row.set("jdbcTypes",M.valueToTree(actual.types()));
                }
                var observations=report.putArray("formatLabels");
                for(var c:labels){
                    int id=c.required("id").asInt();
                    var item=items.remove(id);
                    assertEquals("FORMAT_ONLY",item.at("/candidates/0/kind").asText());
                    var local=item.at("/_private/candidateSql/0").asText();
                    assertTrue(local.startsWith("SELECT "));
                    var original=rows(reader,c.required("sql").asText());
                    var fixed=rows(reader,c.required("fixed").asText());
                    var actual=rows(reader,local);
                    var observation=observations.addObject().put("id",id).put("local",local)
                            .put("fixedErrno",fixed.err()).put("localErrno",actual.err()).put("rows",original.data().size());
                    observation.set("sourceLabels",M.valueToTree(original.labels()));
                    observation.set("fixedLabels",M.valueToTree(fixed.labels()));
                    observation.set("localLabels",M.valueToTree(actual.labels()));
                    M.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("labels.json").toFile(),observations);
                    assertEquals(0,original.err());
                    if(id==22)assertEquals(1054,fixed.err());
                    else {
                        assertEquals(0,fixed.err());
                        check(new Result(0,fixed.labels(),original.types(),original.data()),fixed,false);
                    }
                    check(original,actual,false);
                    observation.put("sameLabelsTypesAndRows",true);
                }
                assertEquals(5,observations.size());
                reader.rollback();
            }
        }
        assertTrue(items.isEmpty());assertEquals(17,evidence.size());assertEquals(build,hash(JAR));
        M.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("evidence.json").toFile(),report);
    }
}
