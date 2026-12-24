package advisor.cli;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OrderedDdlTest {
    @TempDir Path dir; final ObjectMapper json=new ObjectMapper();
    record Result(int exit,JsonNode report,String text){}
    Result run(List<String> sql,String... extras)throws Exception{
        Path script=dir.resolve("script.json");json.writeValue(script.toFile(),sql);
        var args=new ArrayList<>(List.of("workload","--format","json","--digest",
            Path.of(getClass().getResource("/workload/json.fixture.json").toURI()).toString(),"--ordered-ddl",script.toString()));
        args.addAll(List.of(extras));var out=new StringWriter();var err=new StringWriter();
        int rc=Main.run(args.toArray(String[]::new),new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),
            (a,b,c)->{throw new AssertionError("DDL JDBC");});
        return new Result(rc,rc==0?json.readTree(out.toString()):null,out.toString()+err);
    }
    @Test void scratchRequiresExplicitSupportedImageAndDoesNotRunIfIndexStageIgnored()throws Exception{
        var rows=List.of("CREATE TABLE t(id INT)");
        assertFalse(run(rows).report().at("/orderedDdl").has("scratchBuild"));
        assertEquals(2,run(rows,"--ordered-scratch-mysql","latest").exit());
        var skipped=run(rows,"--ordered-scratch-mysql","8.0.44","--soar-rule-policy","--soar-ignore-rules","IDX.*");
        assertEquals("UPSTREAM_INDEX_STAGE_DISABLED",skipped.report().at("/orderedDdl/scratchBuild/reasonCode").asText());
        var outside=run(List.of("CREATE TABLE t(id INT DEFAULT 123)"),"--ordered-scratch-mysql","8.0.20");
        assertEquals("SCRATCH_DDL_NOT_ADMITTED",outside.report().at("/orderedDdl/scratchBuild/reasonCode").asText());
    }
    @Test void orderComesOnlyFromSidecarAndFullCandidateOnlyFromPrivateReport()throws Exception{
        var file=dir.resolve("private.json");
        var r=run(List.of("ALTER TABLE t ADD COLUMN b INT DEFAULT 17291","ALTER TABLE t ADD COLUMN a INT"),
            "--soar-rewrite","mergealter","--accept-soar-semantics","mergealter","--include-sql","--private-report",file.toString());
        assertEquals(0,r.exit,r.text);var batch=r.report.path("orderedDdl");
        assertEquals(2,r.report.path("selectedCount").asInt());assertEquals("ALT.002",batch.at("/findings/0/code").asText());
        assertEquals(List.of(0,1),batch.at("/findings/0/locations").findValues("statementIndex").stream().map(JsonNode::asInt).toList());
        assertEquals("CANDIDATE_GENERATED",batch.at("/rewrite/reasonCode").asText());
        String sql=json.readTree(file.toFile()).at("/orderedDdl/_private/candidateSql").asText();
        assertTrue(sql.indexOf("b INT")<sql.indexOf("a INT"));assertTrue(sql.contains("17291"));
        assertFalse(r.text.contains("17291"));
    }
    @Test void fixedCounterUsesPinnedAffectedTargetsButNeverUsesCaseFoldingToAuthorizeMerges()throws Exception{
        var rows=new ArrayList<String>();var expected=new LinkedHashMap<String,List<Integer>>();
        for(String line:Files.readAllLines(Path.of("benchmarks/business-sql/parity/direct/alter-targets.jsonl"))){
            var c=json.readTree(line);String key=c.path("countedKey").asText().replace("`","");
            if(!key.isEmpty())expected.computeIfAbsent(key,k->new ArrayList<>()).add(rows.size());
            rows.add(c.path("sql").asText());
        }
        expected.values().removeIf(v->v.size()<2);assertFalse(expected.isEmpty());
        var r=run(rows,"--soar-rule-policy");assertEquals(0,r.exit,r.text);
        var actual=new LinkedHashMap<String,List<Integer>>();
        for(var f:r.report.at("/orderedDdl/findings")){
            assertEquals("ALT.002",f.path("code").asText());assertEquals("L2",f.path("severity").asText());
            actual.put(f.path("target").asText(),f.path("locations").findValues("statementIndex").stream().map(JsonNode::asInt).toList());
        }
        assertEquals(expected,actual);
        for(String bad:List.of("DROP INDEX ix ON app.t; SELECT 1","ALTER TABLE app.t RENAME TO app.u; SELECT 1",
                "ALTER TABLE app.t RENAME app.u, ADD x INT; SELECT 1"))
            assertEquals(2,run(List.of(bad),"--soar-rule-policy").exit(),bad);
        var pair=run(List.of("ALTER TABLE T ADD a INT","ALTER TABLE t ADD b INT"),"--soar-rule-policy","--soar-rewrite","mergealter","--accept-soar-semantics","mergealter");
        assertEquals(1,pair.report.at("/orderedDdl/findings").size());
        assertNotEquals("CANDIDATE_GENERATED",pair.report.at("/orderedDdl/rewrite/reasonCode").asText());
    }
    @Test void viewTargetsAreFixedCounterEvidenceOnly()throws Exception{
        var batch=List.of("CREATE VIEW v AS SELECT id FROM t","CREATE OR REPLACE VIEW V AS SELECT id FROM u",
                "ALTER TABLE t ADD x INT","ALTER TABLE t ADD y INT");
        var file=dir.resolve("views.json");
        var r=run(batch,"--soar-rule-policy","--soar-rewrite","mergealter","--accept-soar-semantics","mergealter",
                "--independent-ddl-targets","--include-sql","--private-report",file.toString());
        assertEquals(0,r.exit,r.text);
        var ddl=r.report.path("orderedDdl");assertEquals("VIEW_DDL_NOT_MERGEABLE",ddl.at("/rewrite/reasonCode").asText());
        assertFalse(json.readTree(file.toFile()).path("orderedDdl").has("_private"));
        var view=ddl.path("findings").get(0);assertEquals("v",view.path("target").asText());
        for(var loc:view.path("locations")){
            var sql=batch.get(loc.path("statementIndex").intValue());var span=loc.path("span");
            assertTrue(sql.substring(span.path("start").intValue(),span.path("end").intValue()).equalsIgnoreCase("v"));
        }
        assertEquals("DDL_SHAPE_NOT_PROJECTED",ddl.at("/indexNameHistory/steps/0/reasonCode").asText());
        assertEquals(2,run(List.of("CREATE VIEW v AS SELECT id FROM t; SELECT 1")).exit);
        assertTrue(run(batch.subList(0,2)).report.at("/orderedDdl/findings").isEmpty());
    }
    @Test void fixedIgnoreAppliesToOrderedFindingsNotIndependentRewrite()throws Exception{
        var rows=List.of("ALTER TABLE t ADD a INT","ALTER TABLE t ADD b INT");
        var active=run(rows,"--soar-rule-policy").report().at("/orderedDdl/findings/0");
        assertEquals("ORDERED_TARGET_LOCATIONS",active.path("basis").asText());
        assertEquals("L2",active.path("severity").asText());
        var ddl=run(rows,"--soar-rule-policy","--soar-ignore-rules","ALT.*","--soar-rewrite","mergealter",
                "--accept-soar-semantics","mergealter").report().path("orderedDdl");
        assertTrue(ddl.path("findings").isEmpty());assertEquals("IGNORE_RULE",ddl.at("/suppressedFindings/0/reason").asText());
        assertEquals(2,ddl.at("/suppressedFindings/0/finding/locations").size());
        assertEquals("CANDIDATE_GENERATED",ddl.at("/rewrite/reasonCode").asText());
    }
    @Test void historyReportsConditionalNameConflictAtTheSecondIdentifier()throws Exception{
        var ddl=List.of("CREATE TABLE t(id INT PRIMARY KEY, a INT, KEY idx_a(a))","ALTER TABLE t ADD INDEX `IDX_A` (id)");
        var r=run(ddl);assertEquals(0,r.exit(),r.text());var step=r.report().at("/orderedDdl/indexNameHistory/steps/1");
        assertEquals("DUPLICATE_INDEX_NAME",step.path("reasonCode").asText());assertEquals(1061,step.path("correspondingMysqlErrno").asInt());
        var span=step.at("/location/span");assertEquals("`IDX_A`",ddl.get(1).substring(span.path("start").asInt(),span.path("end").asInt()));
        assertFalse(r.report().at("/orderedDdl/indexNameHistory/executed").asBoolean(true));
    }
    @Test void probeUsesTheExplicitCheckpointWithoutJdbcOrLeakingSampleLiterals()throws Exception{
        var ddl=List.of("CREATE TABLE t(id INT,tenant INT)","ALTER TABLE t ADD KEY idx_tenant(tenant)");
        var probe=dir.resolve("probe.json");String query="SELECT id FROM t WHERE tenant=345678";
        for(int at:List.of(0,1)){
            json.writeValue(probe.toFile(),Map.of("afterStatement",at,"query",query));
            var r=run(ddl,"--ordered-index-probe",probe.toString());assertEquals(0,r.exit,r.text);
            var n=r.report.at("/orderedDdl/indexProbe");assertEquals(at,n.path("afterStatement").intValue());assertFalse(n.path("executed").asBoolean(true));
            assertEquals(at==0?"CANDIDATE_GENERATED":"NO_NEW_CANDIDATE",n.path("reasonCode").asText());
            assertFalse(r.text.contains("345678"));assertFalse(r.text.contains(query));
        }
        Files.writeString(probe,"{\"afterStatement\":0,\"afterStatement\":1,\"query\":\"SELECT 1\"}");
        assertEquals(2,run(ddl,"--ordered-index-probe",probe.toString()).exit());
    }
    @Test void predictedSchemaErrorIsNotAClaimThatMysqlRejectedAStatement()throws Exception{
        var probe=dir.resolve("blocked.json");
        json.writeValue(probe.toFile(),Map.of("afterStatement",1,"query","SELECT a FROM t"));
        var result=run(List.of("CREATE TABLE t(a INT)","ALTER TABLE t ADD a INT"),"--ordered-index-probe",probe.toString());
        var n=result.report.at("/orderedDdl/indexProbe");
        assertEquals("COLUMN_ALREADY_DECLARED",n.path("reasonCode").asText());
        assertEquals("ERR.001",n.path("upstreamCode").asText());assertEquals(1060,n.path("correspondingMysqlErrno").asInt());
        assertFalse(n.path("observedServerError").asBoolean(true));assertTrue(n.path("candidates").isEmpty());
    }
    @Test void diagnosisSurvivesConflictsAndNoConsent()throws Exception{
        var batch=List.of("ALTER TABLE t ADD x INT","ALTER TABLE t ADD x INT");
        var denied=run(batch,"--soar-rewrite","mergealter").report.path("orderedDdl");
        assertEquals("SEMANTIC_CONSENT_REQUIRED",denied.at("/rewrite/reasonCode").asText());assertEquals(1,denied.path("findings").size());
        var conflict=run(batch,"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter").report.path("orderedDdl");
        assertEquals("DDL_DEPENDENCY_OR_CONFLICT",conflict.at("/rewrite/reasonCode").asText());assertEquals(1,conflict.path("findings").size());
    }
    @Test void terminalRenamePreviewPreservesOriginalSpellingAndRequiresConsent()throws Exception{
        int id=0;
        for(String tail:List.of("RENAME new_t","RENAME AS new_t","RENAME TO new_t")){
            var rows=List.of("ALTER TABLE t ADD x INT","ALTER TABLE t "+tail);
            var file=dir.resolve("rename"+ ++id+".json");
            assertEquals("SEMANTIC_CONSENT_REQUIRED",run(rows,"--soar-rewrite","mergealter").report.at("/orderedDdl/rewrite/reasonCode").asText());
            var r=run(rows,"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter","--include-sql","--private-report",file.toString());
            assertEquals(0,r.exit,r.text);assertFalse(r.report.at("/orderedDdl/rewrite/executableDisplay").asBoolean(true));
            assertEquals("ALTER TABLE t ADD x INT, "+tail+";",json.readTree(file.toFile()).at("/orderedDdl/_private/candidateSql").asText());
        }
        for(var tail:List.of("RENAME TO T","RENAME AS db.new_t","RENAME new_t; SELECT 1","RENAME new_t EXTRA")){
            var r=run(List.of("ALTER TABLE t ADD x INT","ALTER TABLE t "+tail),"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter");
            assertTrue(r.exit==2 || !r.report.at("/orderedDdl/rewrite/reasonCode").asText().equals("CANDIDATE_GENERATED"));
        }
        var later=run(List.of("ALTER TABLE t RENAME new_t","ALTER TABLE t ADD x INT"),"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter");
        assertEquals(0,later.exit,later.text);assertNotEquals("CANDIDATE_GENERATED",later.report.at("/orderedDdl/rewrite/reasonCode").asText());
    }
    @Test void independentTargetGroupsAreOptInAtomicAndPrivate()throws Exception{
        var rows=List.of("ALTER TABLE a ADD x INT DEFAULT 17291;", "ALTER TABLE b ADD y INT","ALTER TABLE a ADD z INT");
        String[] consent={"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter"};
        assertEquals("MULTIPLE_TARGETS_NOT_REGROUPED",run(rows,consent).report.at("/orderedDdl/rewrite/reasonCode").asText());
        assertEquals(2,run(rows,"--independent-ddl-targets","--soar-rewrite","mergealter").exit);
        var args=new ArrayList<>(List.of(consent));args.add("--independent-ddl-targets");
        var file=dir.resolve("groups.json");args.addAll(List.of("--include-sql","--private-report",file.toString()));
        var r=run(rows,args.toArray(String[]::new));assertEquals(0,r.exit,r.text);
        assertEquals("CANDIDATE_GENERATED",r.report.at("/orderedDdl/rewrite/reasonCode").asText());
        assertEquals(2,r.report.at("/orderedDdl/rewrite/groups").size());assertFalse(r.text.contains("17291"));
        var full=json.readTree(file.toFile()).at("/orderedDdl/_private/candidateSql");
        assertEquals("ALTER TABLE a ADD x INT DEFAULT 17291, ADD z INT;",full.get(0).asText());
        assertEquals("ALTER TABLE b ADD y INT;",full.get(1).asText());
        for(var last:List.of("ALTER TABLE a ADD X INT","ALTER TABLE A ADD z INT","ALTER TABLE db.a ADD z INT")){
            var bad=run(List.of(rows.get(0),rows.get(1),last),"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter","--independent-ddl-targets");
            assertEquals(0,bad.exit,bad.text);var rewrite=bad.report.at("/orderedDdl/rewrite");
            assertFalse(rewrite.has("groups"));assertFalse(rewrite.path("reasonCode").asText().equals("CANDIDATE_GENERATED"));
        }
    }
    @Test void renamedTablesKeepTheirDeclaredKeysButAmbiguousNamesDoNot()throws Exception{
        for(String op:List.of("RENAME TO", "RENAME AS", "RENAME")){
            var rows=List.of("CREATE TABLE a(id INT,KEY ix(id))","ALTER TABLE a "+op+" b","CREATE INDEX IX ON b(id)");
            var r=run(rows);assertEquals(0,r.exit,r.text);
            assertEquals("TABLE_RENAMED",r.report.at("/orderedDdl/indexNameHistory/steps/1/reasonCode").asText());
            var probe=dir.resolve("renamed-probe.json");
            for(String t:List.of("a","b")){
                json.writeValue(probe.toFile(),Map.of("afterStatement",1,"query","SELECT id FROM "+t+" WHERE id=42"));
                var result=run(rows,"--ordered-index-probe",probe.toString());
                assertEquals(t.equals("a")?"TABLE_NOT_DECLARED":"NO_NEW_CANDIDATE",result.report.at("/orderedDdl/indexProbe/reasonCode").asText());
            }
            assertEquals("DUPLICATE_INDEX_NAME",r.report.at("/orderedDdl/indexNameHistory/steps/2/reasonCode").asText());
        }
        var uncertain=run(List.of("CREATE TABLE a(id INT, KEY ix(id))","ALTER TABLE a RENAME TO A","CREATE INDEX ix ON A(id)"));
        assertEquals("HISTORY_NOT_CONFIRMED",uncertain.report.at("/orderedDdl/indexNameHistory/steps/2/reasonCode").asText());
    }
    @Test void standaloneRenameIsNeverSilentlyLostFromOrderedCandidate()throws Exception{
        var ddl=List.of("ALTER TABLE a ADD x INT","RENAME TABLE a TO b");
        var out=dir.resolve("standalone.json");
        var r=run(ddl,"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter","--include-sql","--private-report",out.toString());
        assertEquals(0,r.exit,r.text);assertEquals("ALTER TABLE a ADD x INT, RENAME TO b;",json.readTree(out.toFile()).at("/orderedDdl/_private/candidateSql").asText());
        var span=r.report.at("/orderedDdl/findings/0/locations/1/span");
        assertEquals("a",ddl.get(1).substring(span.get("start").intValue(),span.get("end").intValue()));
        var rows=List.of("CREATE TABLE a(id INT, KEY ix(id))","RENAME TABLE a TO b","CREATE INDEX ix ON b(id)");
        assertEquals("DUPLICATE_INDEX_NAME",run(rows).report.at("/orderedDdl/indexNameHistory/steps/2/reasonCode").asText());
        assertEquals(2,run(List.of("RENAME TABLE a TO b,c TO d")).exit);
        assertEquals(2,run(List.of("RENAME TABLE a AS b")).exit);
        for(var sql:List.of("RENAME TABLE a TO db.b","RENAME TABLE a TO A")){
            var bad=run(List.of(ddl.getFirst(),sql),"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter");
            assertEquals(0,bad.exit,bad.text);assertNotEquals("CANDIDATE_GENERATED",bad.report.at("/orderedDdl/rewrite/reasonCode").asText());
        }
    }
    @Test void refusedBatchIdentifiesFirstUnsupportedStatementWithoutEchoingSql()throws Exception{
        var r=run(List.of("ALTER TABLE t ADD x INT","SELECT 'private_marker'","ALTER TABLE t ADD y INT"),
            "--soar-rewrite","mergealter","--accept-soar-semantics","mergealter");
        assertEquals(2,r.exit);assertTrue(r.text.contains("第 2 条"),r.text);
        var failure=json.readTree(r.text);
        assertEquals("ORDERED_STATEMENT_UNSUPPORTED",failure.path("reasonCode").asText());
        assertEquals("ordered-ddl",failure.path("source").asText());
        assertEquals(1,failure.path("statementIndex").intValue());
        assertTrue(failure.path("executed").isBoolean());assertFalse(failure.path("executed").asBoolean());
        assertFalse(r.text.contains("private_marker"));assertFalse(r.text.contains("CANDIDATE_GENERATED"));
    }
    @Test void differentTablesAndEmbeddedScriptsDoNotMerge()throws Exception{
        assertTrue(run(List.of("ALTER TABLE db.t ADD x INT","ALTER TABLE alt.t ADD x INT")).report.at("/orderedDdl/findings").isEmpty());
        assertEquals(2,run(List.of("ALTER TABLE t ADD x INT; DROP TABLE t")).exit);
    }
    @Test void dropAndRecreateOnlyChangesTheProjectedCatalog()throws Exception{
        var rows=List.of("CREATE TABLE t(a INT, KEY ix(a))","DROP TABLE t","CREATE TABLE t(a INT)");
        var probe=dir.resolve("after-drop.json");
        json.writeValue(probe.toFile(),Map.of("afterStatement",2,"query","SELECT a FROM t WHERE a=4"));
        var result=run(rows,"--ordered-index-probe",probe.toString());
        assertEquals(0,result.exit,result.text);
        var ddl=result.report.at("/orderedDdl");
        assertEquals("TABLE_DROPPED",ddl.at("/indexNameHistory/steps/1/reasonCode").asText());
        assertEquals("CANDIDATE_GENERATED",ddl.at("/indexProbe/reasonCode").asText());
        assertFalse(ddl.at("/indexProbe/executed").asBoolean(true));
        assertFalse(ddl.has("scratchBuild"));
    }
}
