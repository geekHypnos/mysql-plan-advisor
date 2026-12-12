package advisor.cli;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkloadRewriteTest {
    @TempDir Path dir;
    final ObjectMapper json=new ObjectMapper();
    record Run(int exit,String out,String err){}
    Run run(String sql,String... options)throws Exception{
        var digest=json.createObjectNode();var c=digest.putArray("classes").addObject();
        c.put("checksum","0000000000000001").put("attribute","fingerprint").put("fingerprint","fixture").put("query_count",1);
        c.putObject("metrics").putObject("Query_time").put("sum","1.00");if(sql!=null)c.putObject("example").put("query",sql);
        Path file=dir.resolve("input.json");json.writeValue(file.toFile(),digest);
        var args=new ArrayList<>(List.of("workload","--digest",file.toString(),"--format","json"));args.addAll(List.of(options));
        var out=new StringWriter();var err=new StringWriter();
        int rc=Main.run(args.toArray(String[]::new),new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),
                (a,b,p)->{throw new AssertionError("offline JDBC");});
        return new Run(rc,out.toString(),err.toString());
    }
    @Test void unregisteredGroupByConstRequiresIndependentOfflineRequest() throws Exception {
        String sql="SELECT count(*) FROM t GROUP BY 'private_literal'";
        assertFalse(json.readTree(run(sql).out).at("/items/0").has("directGroupByConst"));
        assertEquals(2,run(sql,"--soar-rewrite","groupbyconst").exit);
        assertEquals(2,run(sql,"--direct-groupbyconst","--mode","compare").exit);
        Path file=dir.resolve("direct.json");
        var r=run(sql,"--direct-groupbyconst","--include-sql","--private-report",file.toString());
        assertEquals(0,r.exit,r.err);var item=json.readTree(r.out).at("/items/0");
        assertFalse(r.out.contains("private_literal"));assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/directGroupByConst/reasonCode").asText());
        assertEquals("SELECT count(*) FROM t",json.readTree(file.toFile()).at("/items/0/_private/directGroupByConstSql").asText().strip());
        for(String input:List.of("SELECT k FROM t GROUP BY 1","SELECT * FROM (SELECT k FROM t GROUP BY 1) v","SELECT k FROM t GROUP BY -1")){
            assertEquals("SEMANTICS_CHANGE_PREVIEW",json.readTree(run(input,"--direct-groupbyconst").out).at("/items/0/directGroupByConst/reasonCode").asText());
        }
        for(String input:List.of("SELECT k FROM t GROUP BY k, 1","SELECT k FROM t GROUP BY -1.50","SELECT k FROM t GROUP BY NULL","SELECT 1")){
            assertEquals("NO_LITERAL_ONLY_GROUP",json.readTree(run(input,"--direct-groupbyconst").out).at("/items/0/directGroupByConst/reasonCode").asText());
        }
    }
    @Test void directGroupDistinguishesLiteralDataFromComments() throws Exception {
        for(String key:List.of("'tag#1', :param","\"abc\"","b'01'","'a/*b'","'a--b'")){
            var probe=json.readTree(run("SELECT k FROM t GROUP BY "+key,"--direct-groupbyconst").out).at("/items/0/directGroupByConst");
            assertEquals("SEMANTICS_CHANGE_PREVIEW",probe.path("reasonCode").asText(),key);
            assertFalse(probe.path("executable").asBoolean(true));
        }
        for(String key:List.of("(1)","-0x20","true","k, :param")){
            assertEquals("NO_LITERAL_ONLY_GROUP",json.readTree(run("SELECT k FROM t GROUP BY "+key,"--direct-groupbyconst").out)
                    .at("/items/0/directGroupByConst/reasonCode").asText(),key);
        }
        var comment=json.readTree(run("SELECT k FROM t GROUP BY 1, /* retain me */ 2","--direct-groupbyconst").out).at("/items/0/directGroupByConst");
        assertEquals("UNSUPPORTED_DIRECT_INPUT",comment.path("reasonCode").asText());
        assertFalse(comment.has("maskedSql"));
    }
    @Test void orderedPreviewIsPrivateAndNotVerified() throws Exception {
        Path file=dir.resolve("private.json");String sql="SELECT a FROM t WHERE 1=1 AND a='PRIVATE_SENTINEL'";
        var r=run(sql,"--soar-rewrite","alwaystrue","--include-sql","--private-report",file.toString());
        assertEquals(0,r.exit,r.err);var item=json.readTree(r.out).at("/items/0");
        assertEquals("alwaystrue",item.at("/candidates/0/ruleCode").asText());
        assertEquals("OFFLINE_MODE",item.at("/verification/reasonCode").asText());assertFalse(r.out.contains("PRIVATE_SENTINEL"));
        var candidate=json.readTree(file.toFile()).at("/items/0/_private/candidateSql/0").asText();
        assertTrue(candidate.contains("'PRIVATE_SENTINEL'"));assertFalse(candidate.contains("1=1"));
        assertEquals(2,run(sql,"--soar-rewrite","alwaystrue","--include-sql","--private-report",file.toString()).exit);
    }
    @Test void customDelimiterIsLastPrivateFormattingStepNotExecutableSql()throws Exception{
        Path file=dir.resolve("delimiter.json");
        var r=run("select 'SECRET$$' from t","--soar-rewrite","standard,delimiter","--client-delimiter","$$",
                "--include-sql","--private-report",file.toString());
        assertEquals(0,r.exit,r.err);assertFalse(r.out.contains("SECRET"));
        var item=json.readTree(file.toFile()).at("/items/0");
        assertEquals("SELECT 'SECRET$$' FROM t$$",item.at("/_private/candidateSql/0").asText());
        assertEquals(1,item.at("/rewriteSteps/1/inputVersion").asInt());
        assertEquals("FORMAT_ONLY",item.at("/candidates/0/kind").asText());
        assertFalse(item.at("/candidates/0/executableDisplay").asBoolean(true));
        assertEquals(0,run("SELECT 1","--client-delimiter","$$").exit);
        assertEquals(2,run("SELECT 1","--soar-rewrite","delimiter","--client-delimiter","abc").exit);
        assertEquals(2,run("SELECT 1","--soar-rewrite","delimiter","--client-delimiter","$$","--mode","compare").exit);
    }
    @Test void customDelimiterAndFormattingStayIdempotentOnPrivateResults()throws Exception{
        for(String delimiter:List.of("//","$$")){
            var file=dir.resolve("formatted-"+(delimiter.equals("//")?"slash":"dollar")+".json");
            String sql="select id from t where id in(1,2);";
            var first=run(sql,"--soar-rewrite","delimiter,standard","--client-delimiter",delimiter,
                    "--include-sql","--private-report",file.toString());
            assertEquals(0,first.exit,first.err);
            String output=json.readTree(file.toFile()).at("/items/0/_private/candidateSql/0").asText();
            assertEquals("SELECT id FROM t WHERE id IN (1, 2)"+delimiter,output);
            for(String terminated:List.of(output,"select  1"+delimiter)){
                var second=run(terminated,"--soar-rewrite","standard,delimiter","--client-delimiter",delimiter);
                var item=json.readTree(second.out).at("/items/0");
                assertTrue(item.path("candidates").isEmpty(),terminated);
                assertFalse(item.at("/rewriteSteps/1/explanation").asText().isBlank(),terminated);
            }
        }
    }
    @Test void eachStepLocatesItsOwnInputEvenAfterARefusalAndFormatting()throws Exception{
        String sql="select   'private🐱'    from t";
        var file=dir.resolve("versions.json");
        var result=run(sql,"--soar-rewrite","delimiter,standard,innull","--include-sql","--private-report",file.toString());
        assertEquals(0,result.exit,result.err);assertFalse(result.out.contains("private🐱"));
        var item=json.readTree(file.toFile()).at("/items/0");var steps=item.path("rewriteSteps");
        assertEquals("UPSTREAM_NO_OP",steps.get(0).path("reasonCode").asText());
        assertEquals("example.query",steps.get(1).path("inputSource").asText());
        assertEquals("standard",steps.get(1).path("rule").asText());
        var last=steps.get(2);
        assertEquals("delimiter",last.path("rule").asText());
        String input=item.path("_private").at(last.path("inputSource").asText()).textValue();
        assertEquals("SELECT 'private🐱' FROM t",input);
        var loc=last.at("/locations/0");assertEquals("t",input.substring(loc.path("start").asInt(),loc.path("end").asInt()));
        assertEquals("UTF16_HALF_OPEN",last.path("spanConvention").asText());
        String output=item.at("/_private/rewriteVersions/1").asText();
        var again=json.readTree(run(output,"--soar-rewrite","standard,delimiter").out).at("/items/0");
        assertTrue(again.path("candidates").isEmpty());
    }
    @Test void rawDelimiterDiagnosticDoesNotRequireOrGenerateARewrite()throws Exception{
        for(String sql:List.of("USE private_schema;","USE private_schema//","SHOW DATABASES_EXTRA","SELECT 1")){
            var r=run(sql,"--client-delimiter","//");assertEquals(0,r.exit,r.err);
            var item=json.readTree(r.out).at("/items/0");assertFalse(r.out.contains("private_schema"));
            assertEquals(sql.equals("USE private_schema;")||sql.startsWith("SHOW"),item.path("findings").toString().contains("LIT.004"));
            assertTrue(item.path("candidates").isEmpty());assertEquals("OFFLINE_MODE",item.at("/verification/reasonCode").asText());
        }
    }
    @Test void delimiterAloneAlsoAcceptsSingleNonTuningStatement()throws Exception{
        var r=run("SHOW TABLES","--soar-rewrite","delimiter","--client-delimiter","//");
        assertEquals(0,r.exit,r.err);
        assertEquals("CANDIDATE_GENERATED",json.readTree(r.out).at("/items/0/rewriteSteps/0/reasonCode").asText());
    }
    @Test void publicRefusalsExplainWhyWithoutCopyingDriverOrParserText() throws Exception {
        for(var c:List.of(List.of("DELETE FROM t WHERE id=1","truncate","无条件"),
                List.of("SELECT a FROM t","unionall","UNION"),
                List.of("UPDATE t SET a=1 WHERE a=1","dmlorderby","排序"))){
            var r=run(c.get(0),"--soar-rewrite",c.get(1),"--accept-soar-semantics",c.get(1));
            assertEquals(0,r.exit);assertTrue(json.readTree(r.out).at("/items/0/rewriteSteps/0/explanation")
                    .asText().contains(c.get(2)),r::out);
        }
        for(String secret:List.of("隐私表名：绝密。","driver echoed SELECT literal_secret"))
            assertFalse(RewriteExplanation.publicText(advisor.core.StatementRewriteSequence.Rule.HAVING,secret,"RULE_PRECONDITION_NOT_MET").contains(secret));
        var step=json.readTree(run("DELETE FROM t","--soar-rewrite","truncate").out).at("/items/0/rewriteSteps/0");
        assertTrue(step.path("explanation").asText().contains("确认"));
    }
    @Test void riskyRewriteNeedsSeparateConsentAndNeverRuns()throws Exception{
        var r=run("DELETE FROM t","--soar-rewrite","truncate");
        assertEquals(0,r.exit,r.err);assertEquals("SEMANTIC_CONSENT_REQUIRED",json.readTree(r.out).at("/items/0/rewriteSteps/0/reasonCode").asText());
        var accepted=run("DELETE FROM t","--soar-rewrite","truncate","--accept-soar-semantics","truncate");
        assertEquals(0,accepted.exit,accepted.err);var item=json.readTree(accepted.out).at("/items/0");
        assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/candidates/0/kind").asText());assertFalse(item.at("/candidates/0/executableDisplay").asBoolean());
    }
    @Test void orRewriteDistinguishesAbsentPredicateFromMissingColumnProof()throws Exception{
        for(String predicate:List.of("id=1","id=1 OR id IS NULL","id!=1 OR id!=2 OR id=3","id=1 OR other_id=2")){
            var r=run("SELECT id FROM t WHERE "+predicate,"--soar-rewrite","or2in");
            var step=json.readTree(r.out).at("/items/0/rewriteSteps/0");
            assertEquals("RULE_PRECONDITION_NOT_MET",step.path("reasonCode").asText(),predicate);
            assertTrue(step.path("explanation").asText().contains("没有可合并"),step::toString);
        }
        var viable=run("SELECT id FROM t a WHERE a.id=1 OR id=2","--soar-rewrite","or2in");
        assertEquals("METADATA_REQUIRED",json.readTree(viable.out).at("/items/0/rewriteSteps/0/reasonCode").asText());
    }
    @Test void countRewriteReportsStructuralRefusalsWithoutAskingForMetadata()throws Exception{
        var cases=Map.of("SELECT COUNT(k) FROM t GROUP BY 1","AGGREGATE_GROUP_ORDINAL",
                "SELECT COUNT(m.k) FROM t GROUP BY 1","UNRESOLVED_COUNT_QUALIFIER",
                "SELECT COUNT(*) AS n FROM t","RULE_PRECONDITION_NOT_MET",
                "SELECT COUNT(b.k) FROM a LEFT JOIN b ON a.id=b.id","RULE_PRECONDITION_NOT_MET",
                "SELECT COUNT(k) AS n FROM t","METADATA_REQUIRED");
        for(var c:cases.entrySet()){
            var item=json.readTree(run(c.getKey(),"--soar-rewrite","countstar").out).at("/items/0");
            var step=item.at("/rewriteSteps/0");
            assertEquals(c.getValue(),step.path("reasonCode").asText(),c.getKey());
            if(c.getKey().contains("COUNT(*)"))assertTrue(step.path("explanation").asText().contains("已经"));
            if(c.getKey().contains("LEFT JOIN"))assertTrue(step.path("explanation").asText().contains("外连接"));
            assertTrue(item.path("candidates").isEmpty());
        }
    }
    @Test void explicitDistinctStarPreviewIsOfflineOnlyAndNeverClaimsUniqueness()throws Exception{
        for(String projection:List.of("*","f.*")){
            String q="SELECT DISTINCT "+projection+" FROM film f WHERE f.id=12733";
            Path file=dir.resolve("distinct-"+projection.length()+".json");
            var r=run(q,"--soar-rewrite","distinctstar","--accept-soar-semantics","distinctstar","--include-sql","--private-report",file.toString());
            assertEquals(0,r.exit,r.err);var c=json.readTree(r.out).at("/items/0/candidates/0");
            assertEquals("SEMANTICS_CHANGE_PREVIEW",c.path("kind").asText());assertFalse(c.path("executableDisplay").asBoolean(true));
            assertTrue(c.get("preconditions").toString().contains("重复"));assertFalse(r.out.contains("12733"));
            assertEquals("SELECT * FROM film f WHERE f.id=12733",json.readTree(file.toFile()).at("/items/0/_private/candidateSql/0").asText());
        }
        for(String q:List.of("SELECT DISTINCT col FROM film","SELECT DISTINCT other.* FROM film","SELECT DISTINCT * FROM film, city",
                "SELECT COUNT(DISTINCT *) FROM film","SELECT 'DISTINCT *' FROM film")){
            var r=run(q,"--soar-rewrite","distinctstar","--accept-soar-semantics","distinctstar");
            assertEquals(0,r.exit,r.err);assertTrue(json.readTree(r.out).at("/items/0/candidates").isEmpty());
        }
        assertEquals(2,run("SELECT DISTINCT * FROM film","--mode","compare","--soar-rewrite","distinctstar","--accept-soar-semantics","distinctstar").exit);
    }
    @Test void distinctStarExplainsInvalidAggregateRatherThanRequestingUniqueKey() throws Exception {
        for(String q:List.of("SELECT COUNT(DISTINCT *) FROM film","SELECT count(DISTINCT f.*) AS n FROM film f")){
            for(boolean explicit:List.of(false,true)){
                var r=explicit?run(q,"--soar-rewrite","distinctstar","--accept-soar-semantics","distinctstar"):run(q,"--soar-rewrite","distinctstar");
                var item=json.readTree(r.out).at("/items/0");
                assertTrue(item.at("/rewriteSteps/0/explanation").asText().contains("COUNT(DISTINCT *)"),q);
                assertEquals("RULE_PRECONDITION_NOT_MET",item.at("/rewriteSteps/0/reasonCode").asText());
                assertTrue(item.path("candidates").isEmpty());
            }
        }
        for(String q:List.of("SELECT COUNT(DISTINCT k) FROM film","SELECT 'COUNT(DISTINCT *)' FROM film")){
            assertFalse(json.readTree(run(q,"--soar-rewrite","distinctstar").out).at("/items/0/rewriteSteps/0/explanation")
                    .asText().contains("COUNT(DISTINCT *)"));
        }
    }
    @Test void groupedHavingCompatibilityPreviewKeepsWherePrecedenceAndSkipsAggregates()throws Exception{
        String sql="SELECT state, COUNT(*) FROM drivers WHERE x=1 OR y=2 GROUP BY state HAVING state IN ('private_state','TX') ORDER BY state";
        Path file=dir.resolve("having.json");
        var r=run(sql,"--soar-rewrite","having","--accept-soar-semantics","having","--include-sql","--private-report",file.toString());
        assertEquals(0,r.exit,r.err);var row=json.readTree(r.out).at("/items/0");
        assertEquals("SEMANTICS_CHANGE_PREVIEW",row.at("/candidates/0/kind").asText());
        assertFalse(r.out.contains("private_state"));assertFalse(row.at("/candidates/0/executableDisplay").asBoolean(true));
        var loc=row.at("/rewriteSteps/0/locations/0");
        assertEquals("state IN ('private_state','TX')",sql.substring(loc.get("start").asInt(),loc.get("end").asInt()));
        assertEquals("SELECT state, COUNT(*) FROM drivers WHERE (x=1 OR y=2) AND state IN ('private_state','TX') GROUP BY state ORDER BY state",
            json.readTree(file.toFile()).at("/items/0/_private/candidateSql/0").asText());
        var second=dir.resolve("having-or.json");
        String both="SELECT state, COUNT(*) FROM drivers WHERE x=1 OR y=2 GROUP BY state HAVING state=3 OR state=4";
        var mixed=run(both,"--soar-rewrite","having","--accept-soar-semantics","having","--include-sql","--private-report",second.toString());
        assertEquals(0,mixed.exit,mixed.err);
        assertEquals("SELECT state, COUNT(*) FROM drivers WHERE (x=1 OR y=2) AND (state=3 OR state=4) GROUP BY state",
            json.readTree(second.toFile()).at("/items/0/_private/candidateSql/0").asText());
        for(String filter:List.of("COUNT(*)>1","n>1","state=1 OR COUNT(*)>2")){
            var bad=run("SELECT state, COUNT(*) AS n FROM drivers GROUP BY state HAVING "+filter,"--soar-rewrite","having","--accept-soar-semantics","having");
            assertEquals(0,bad.exit,bad.err);assertTrue(json.readTree(bad.out).at("/items/0/candidates").isEmpty());
        }
        assertEquals(2,run(sql,"--soar-rewrite","having","--accept-soar-semantics","having","--mode","analyze").exit);
    }
    @Test void fixedSubqueryPreviewIsAReferenceNotAnExecutableJoin()throws Exception{
        int n=0;
        for(String file:List.of("subquery-join.jsonl","subquery-contexts.jsonl"))
            for(String line:Files.readAllLines(Path.of("benchmarks/business-sql/parity/direct",file))){
                var ref=json.readTree(line);
                String sql=ref.path("input").asText();
                var path=dir.resolve("sub-"+(++n)+".json");
                var r=run(sql,"--soar-rewrite","sub2join","--accept-soar-semantics","sub2join",
                        "--include-sql","--private-report",path.toString());
                assertEquals(0,r.exit,r.err);
                assertFalse(r.out.contains("private_fixture"));assertFalse(r.out.contains("_private"));
                var row=json.readTree(r.out).at("/items/0");
                assertEquals("OFFLINE_MODE",row.at("/verification/reasonCode").asText());
                assertFalse(row.has("measurement"));
                var step=row.at("/rewriteSteps/0");
                String why=step.path("explanation").asText();
                if(sql.contains("EXISTS")){
                    assertTrue(row.path("candidates").isEmpty());
                    assertTrue(why.contains("EXISTS"),why);
                    continue;
                }
                var candidate=row.at("/candidates/0");
                assertEquals("SEMANTICS_CHANGE_PREVIEW",candidate.path("kind").asText(),sql);
                assertTrue(candidate.path("comparisonOnly").asBoolean());
                assertFalse(candidate.path("executableDisplay").asBoolean(true));
                assertTrue(why.contains(sql.contains("NOT IN")?"未加入":"重复"),why);
                if(sql.contains(" OR "))assertTrue(why.contains("优先级"),why);
                if(sql.contains("o.id"))assertTrue(why.contains("别名"),why);
                var loc=step.at("/locations/0");
                String fragment=sql.substring(loc.path("start").asInt(),loc.path("end").asInt());
                assertTrue(fragment.contains(" IN (SELECT") && fragment.endsWith(")"),fragment);
                String text=json.readTree(path.toFile()).at("/items/0/_private/candidateSql/0").asText();
                assertFalse(text.isBlank());
                if(n<=2)assertEquals(ref.path("fixed").asText(),text.toLowerCase(Locale.ROOT));
                var writer=new StringWriter();
                WorkloadCommand.print(json.readTree(r.out),new PrintWriter(writer,true));
                assertTrue(writer.toString().contains(why));
                assertFalse(writer.toString().contains("private_fixture"));
            }
        assertEquals(28,n);
    }
    @Test void fixedMembershipDoesNotBypassNormalProofOrExecutionBoundaries()throws Exception{
        String sql="SELECT * FROM t1 WHERE id IN (SELECT id FROM t2)";
        var normal=run(sql,"--soar-rewrite","sub2join");
        assertEquals("METADATA_REQUIRED",json.readTree(normal.out).at("/items/0/rewriteSteps/0/reasonCode").asText());
        for(String mode:List.of("analyze","compare"))
            assertEquals(2,run(sql,"--mode",mode,"--soar-rewrite","sub2join","--accept-soar-semantics","sub2join").exit);
        assertEquals(2,run(sql,"--soar-rewrite","sub2join,standard","--accept-soar-semantics","sub2join").exit);
        for(String input:List.of(sql+"; SELECT 1",sql+" LIMIT 1",sql+" AND x=?",
                "SELECT * FROM t1 WHERE (id,k) IN (SELECT id,k FROM t2)",
                "SELECT * FROM t1 WHERE id IN (SELECT id FROM t1)",
                "SELECT * FROM t1 WHERE id IN (SELECT z.id FROM t2)",
                "SELECT * FROM t1 WHERE id IN (SELECT id FROM t2) OR x=1",
                "SELECT * FROM t1 WHERE id IN (SELECT id FROM t2) AND k IN (SELECT k FROM t3)",
                "DELETE FROM t1 WHERE id IN (SELECT id FROM t2)")){
            var r=run(input,"--soar-rewrite","sub2join","--accept-soar-semantics","sub2join");
            assertEquals(0,r.exit,r.err);
            var row=json.readTree(r.out).at("/items/0");
            assertTrue(row.path("candidates").isEmpty(),input);
            assertFalse(row.at("/rewriteSteps/0/explanation").asText().isBlank(),input);
        }
    }
    @Test void offlineOrPreviewKeepsParenthesesAndRejectsUnboundOrMixedInputs()throws Exception{
        String q="SELECT id FROM t a WHERE (a.id=1 OR a.id=2) OR a.id=3";
        var path=dir.resolve("or.json");
        var r=run(q,"--soar-rewrite","or2in","--accept-soar-semantics","or2in","--include-sql","--private-report",path.toString());
        assertEquals(0,r.exit,r.err);var item=json.readTree(r.out).at("/items/0");
        assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/candidates/0/kind").asText());
        assertEquals("SELECT id FROM t a WHERE (a.id IN (1, 2)) OR a.id=3",json.readTree(path.toFile()).at("/items/0/_private/candidateSql/0").asText());
        var dedup=dir.resolve("or-values.json");
        var repeated=run("SELECT id FROM t WHERE id IN ('or_secret','or_secret') OR id='or_secret'",
            "--soar-rewrite","or2in","--accept-soar-semantics","or2in","--include-sql","--private-report",dedup.toString());
        assertEquals(0,repeated.exit,repeated.err);assertFalse(repeated.out.contains("or_secret"));
        assertEquals("SELECT id FROM t WHERE id = 'or_secret'",json.readTree(dedup.toFile()).at("/items/0/_private/candidateSql/0").asText());
        for(String where:List.of("z.id=1 OR z.id=2","a.id=1 OR a.id='2'","a.id=? OR a.id=2","a.id=1 OR a.id IS NULL")){
            var bad=run("SELECT id FROM t a WHERE "+where,"--soar-rewrite","or2in","--accept-soar-semantics","or2in");
            assertEquals(0,bad.exit,bad.err);assertTrue(json.readTree(bad.out).at("/items/0/candidates").isEmpty());
        }
        assertEquals(2,run(q,"--soar-rewrite","or2in","--accept-soar-semantics","or2in","--mode","compare").exit);
    }
    @Test void fixedJoinOrPreservesOuterJoinScopesAndUtf16Spans()throws Exception{
        String sql="SELECT x.id FROM t x LEFT JOIN u y ON x.id=y.id AND (y.k='密🔑secret' OR y.k='b') WHERE x.k=1 OR x.k=2";
        var file=dir.resolve("join-or.json");
        var run=run(sql,"--soar-rewrite","or2in","--accept-soar-semantics","or2in","--include-sql","--private-report",file.toString());
        assertEquals(0,run.exit,run.err);
        assertFalse(run.out.contains("secret"));
        var item=json.readTree(run.out).at("/items/0");
        assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/candidates/0/kind").asText());
        assertFalse(item.at("/candidates/0/executableDisplay").asBoolean(true));
        assertEquals("SELECT x.id FROM t x LEFT JOIN u y ON x.id=y.id AND (y.k IN ('密🔑secret', 'b')) WHERE x.k IN (1, 2)",
                json.readTree(file.toFile()).at("/items/0/_private/candidateSql/0").asText());
        var terms=new ArrayList<String>();
        for(var loc:item.at("/rewriteSteps/0/locations"))terms.add(sql.substring(loc.get("start").asInt(),loc.get("end").asInt()));
        assertEquals(List.of("y.k='b'","x.k=2"),terms);
        for(String mode:List.of("analyze","compare"))
            assertEquals(2,run(sql,"--mode",mode,"--soar-rewrite","or2in","--accept-soar-semantics","or2in").exit);
    }
    @Test void fixedJoinOrDoesNotCrossAliasesScopesOrUnboundInputs()throws Exception{
        String prefix="SELECT x.id FROM t x LEFT JOIN u y ";
        for(String tail:List.of("ON y.k=1 OR y.k=2", "ON x.k=y.k WHERE x.id=1 OR y.id=2",
                "ON x.k=1 WHERE x.k=2", "ON x.k=y.k WHERE k=1 OR k=2", "USING(k) WHERE k=1 OR k=2",
                "ON x.k=y.k WHERE x.k=? OR x.k=2", "ON x.k=y.k WHERE x.k=1 OR x.k='secret'",
                "ON (z.id=1 OR z.id=2) JOIN t z ON x.id=z.id WHERE x.k=1 OR x.k=2",
                "ON (y.id=1 OR y.id=2) WHERE z.k=1 OR z.k=2")){
            var run=run(prefix+tail,"--soar-rewrite","or2in","--accept-soar-semantics","or2in");
            var item=json.readTree(run.out).at("/items/0");
            assertFalse(run.out.contains("secret"));
            assertTrue(item.path("candidates").isEmpty(),tail);
            assertFalse(item.at("/rewriteSteps/0/explanation").asText().isBlank(),tail);
        }
    }
    @Test void orWritePreviewPreservesTargetsAndUsesOriginalUtf16Spans()throws Exception{
        int n=0;
        for(String sql:List.of(
                "UPDATE t AS a SET note='密🔑secret', k=2 WHERE a.id=1 OR a.id=2 ORDER BY k LIMIT 1;",
                "DELETE FROM t WHERE id=1 OR id=2 ORDER BY k DESC LIMIT 2",
                "INSERT INTO d (id) SELECT id FROM t WHERE id=1 OR id=2;",
                "REPLACE INTO d SELECT id FROM t WHERE id=1 OR id=2 UNION ALL SELECT id FROM u WHERE id=1 OR id=2",
                "SELECT a.id FROM t a WHERE a.id=1 OR a.id=2 UNION ALL SELECT a.id FROM u a WHERE a.id=1 OR a.id=2")){
            var path=dir.resolve("write-or-"+n+++".json");
            var r=run(sql,"--soar-rewrite","or2in","--accept-soar-semantics","or2in","--include-sql","--private-report",path.toString());
            assertEquals(0,r.exit,r.err);
            assertFalse(r.out.contains("secret"));
            var item=json.readTree(r.out).at("/items/0");
            assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/candidates/0/kind").asText(),sql);
            assertFalse(item.at("/candidates/0/executableDisplay").asBoolean(true));
            assertFalse(item.has("measurement"));
            var col=sql.contains("a.id")?"a.id":"id";
            var want=sql.replace(col+"=1 OR "+col+"=2",col+" IN (1, 2)");
            assertEquals(want,json.readTree(path.toFile()).at("/items/0/_private/candidateSql/0").asText());
            var locations=item.at("/rewriteSteps/0/locations");
            assertEquals(sql.contains("UNION")?2:1,locations.size());
            int last=0;
            for(var loc:locations){
                int at=sql.indexOf(col+"=2",last);
                assertEquals(at,loc.path("start").asInt());
                last=loc.path("end").asInt();
                assertEquals(col+"=2",sql.substring(at,last));
            }
            assertTrue(json.readTree(run(sql,"--soar-rewrite","or2in").out).at("/items/0/candidates").isEmpty());
            for(String mode:List.of("analyze","compare"))
                assertEquals(2,run(sql,"--soar-rewrite","or2in","--accept-soar-semantics","or2in","--mode",mode).exit());
        }
    }
    @Test void orWritePreviewRejectsUnsupportedSiblingsAndIncompleteWritesAtomically()throws Exception{
        for(String sql:List.of("UPDATE t SET k=? WHERE id=1 OR id=2",
                "UPDATE t SET k=(SELECT k FROM s) WHERE id=1 OR id=2",
                "UPDATE t JOIN s ON s.id=t.id SET t.k=3 WHERE t.id=1 OR t.id=2",
                "DELETE t FROM t JOIN u ON t.id=u.id WHERE t.id=1 OR t.id=2",
                "DELETE FROM t WHERE id=1 OR id='secret'",
                "DELETE FROM t WHERE id=1 OR id=2; DELETE FROM u",
                "UPDATE t SET k=1 WHERE id=1 OR id=2 /*! ORDER BY k */",
                "INSERT INTO d SELECT id FROM t WHERE id=1 OR id=2 ON DUPLICATE KEY UPDATE id=4",
                "INSERT INTO d SELECT id FROM t WHERE id=1 OR id=2 UNION ALL SELECT id FROM u WHERE z.id=1 OR z.id=2",
                "REPLACE INTO d SELECT id FROM t WHERE id=1 OR id=2 UNION ALL SELECT id FROM u WHERE id=?",
                "SELECT id FROM t WHERE id=1 UNION ALL SELECT id FROM t WHERE id=2")){
            var r=run(sql,"--soar-rewrite","or2in","--accept-soar-semantics","or2in");
            assertEquals(0,r.exit,r.err);
            assertFalse(r.out.contains("secret"));
            var item=json.readTree(r.out).at("/items/0");
            assertTrue(item.path("candidates").isEmpty(),sql);
            var why=item.at("/rewriteSteps/0/explanation").asText();
            assertFalse(why.isBlank(),sql);
            if(sql.contains("?"))assertTrue(why.contains("未绑定"),why);
            if(sql.contains("secret"))assertTrue(why.contains("类型不一致"),why);
        }
    }
    @Test void fixedOrPreviewMatchesPinnedCliWithNeighboringFilters()throws Exception{
        int n=0;
        for(String line:java.nio.file.Files.readAllLines(java.nio.file.Path.of("benchmarks/business-sql/parity/direct/or-contexts.jsonl"))){
            var c=json.readTree(line);String sql=c.path("sql").asText(),fixed=c.path("fixed").asText();
            var file=dir.resolve("or-context-"+n+++".json");
            var r=run(sql,"--soar-rewrite","or2in","--accept-soar-semantics","or2in","--include-sql","--private-report",file.toString());
            assertEquals(0,r.exit,r.err);var item=json.readTree(r.out).at("/items/0");
            if(sql.equals(fixed))assertTrue(item.path("candidates").isEmpty(),sql);
            else{
                assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/candidates/0/kind").asText(),sql);
                String actual=json.readTree(file.toFile()).at("/items/0/_private/candidateSql/0").asText();
                // The oracle corpus here contains only unquoted lower-case identifiers and integers.
                assertEquals(fixed,actual.toLowerCase(java.util.Locale.ROOT),sql);
            }
        }
        assertEquals(16,n);
    }
    @Test void countstarCompatibilityPreviewIsExplicitAndNeverExecutable()throws Exception{
        int n=0;
        for(String line:java.nio.file.Files.readAllLines(java.nio.file.Path.of("benchmarks/business-sql/parity/direct/count-projections.jsonl"))){
            var c=json.readTree(line);String sql=c.path("sql").asText(),fixed=c.path("fixed").asText();
            var file=dir.resolve("count-preview-"+n+++".json");
            var r=run(sql,"--soar-rewrite","countstar","--accept-soar-semantics","countstar","--include-sql","--private-report",file.toString());
            assertEquals(0,r.exit,r.err);var item=json.readTree(r.out).at("/items/0");
            if(sql.contains("count(1)")||sql.contains("count(*)")||sql.contains("count(col+1)")){
                assertTrue(item.path("candidates").isEmpty(),sql);continue;
            }
            assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/candidates/0/kind").asText(),sql);
            assertFalse(item.at("/candidates/0/executableDisplay").asBoolean(true));
            String actual=json.readTree(file.toFile()).at("/items/0/_private/candidateSql/0").asText();
            assertEquals(fixed,actual.replace("from tbl t","from tbl as t"),sql);
        }
        assertEquals(11,n);
        for(String bad:List.of("select count(id) from t where id=?","select count(/* keep */id) from t",
                "select count(id) from t; select 1","update t set v=1","select app.count(id) from t")){
            var r=run(bad,"--soar-rewrite","countstar","--accept-soar-semantics","countstar");
            assertTrue(json.readTree(r.out).at("/items/0/candidates").isEmpty(),bad);
        }
        for(String mode:List.of("analyze","compare"))
            assertEquals(2,run("select count(id) from t","--soar-rewrite","countstar","--accept-soar-semantics","countstar","--mode",mode).exit);
    }
    @Test void offlineMetadataReasonsNameTheMissingProofNotThePrivateValue()throws Exception{
        for(var entry:Map.of("or2in","比较类型","countstar","非空","distinctstar","唯一键",
                "sub2join","重复行","star2columns","可见列","insertcolumns","列顺序").entrySet()){
            String sql=entry.getKey().equals("insertcolumns")?"INSERT INTO t VALUES ('sample_SECRET')":
                    entry.getKey().equals("star2columns")?"SELECT * FROM t WHERE k='sample_SECRET'":
                    entry.getKey().equals("sub2join")?"SELECT k FROM t WHERE k IN (SELECT k FROM u) AND k='sample_SECRET'":
                    entry.getKey().equals("distinctstar")?"SELECT DISTINCT * FROM t WHERE k='sample_SECRET'":
                    "SELECT count(k) FROM t WHERE k='sample_SECRET' OR k='other'";
            var r=run(sql,"--soar-rewrite",entry.getKey());
            assertEquals(0,r.exit,r.err);var step=json.readTree(r.out).at("/items/0/rewriteSteps/0");
            assertEquals("METADATA_REQUIRED",step.path("reasonCode").asText());
            assertTrue(step.path("explanation").asText().contains(entry.getValue()),step::toString);
            assertFalse(r.out.contains("sample_SECRET"));
        }
    }
    @Test void explicitColumnsNeedNeitherExpansionNorCatalog()throws Exception{
        var result=run("SELECT a,b FROM t","--soar-rewrite","star2columns");
        var step=json.readTree(result.out).at("/items/0/rewriteSteps/0");
        assertEquals("RULE_PRECONDITION_NOT_MET",step.path("reasonCode").asText());
        assertEquals("当前投影没有需要展开的星号。",step.path("explanation").asText());
    }
    @Test void subqueryRewriteDoesNotAskForMetadataWhenStructureAlreadyRulesItOut()throws Exception{
        for(var e:Map.of("SELECT k FROM t","合取条件",
                "SELECT k FROM t WHERE k=1 OR k IN (SELECT k FROM u)","合取条件",
                "SELECT k FROM t WHERE k IN (SELECT k FROM u) AND k IN (SELECT k FROM v)","多个",
                "SELECT k FROM t WHERE EXISTS (SELECT id FROM u WHERE u.k=1)","关联键").entrySet()){
            var r=run(e.getKey(),"--soar-rewrite","sub2join");
            assertEquals(0,r.exit,r.err);var step=json.readTree(r.out).at("/items/0/rewriteSteps/0");
            assertEquals("RULE_PRECONDITION_NOT_MET",step.path("reasonCode").asText());
            assertTrue(step.path("explanation").asText().contains(e.getValue()),step::toString);
        }
    }
    @Test void registrySeverityOnlyInExplicitPolicy()throws Exception{
        String sql="SELECT * FROM t";
        for(boolean fixed:List.of(false,true)){
            var r=run(sql,fixed?new String[]{"--soar-rule-policy"}:new String[]{});
            var list=json.readTree(r.out).at("/items/0/findings");
            var hit=java.util.stream.StreamSupport.stream(list.spliterator(),false)
                    .filter(n->"CLA.001".equals(n.path("code").asText())).findFirst().orElseThrow();
            if(fixed)assertEquals("L4",hit.path("severity").asText());
            else assertFalse(hit.has("severity"));
        }
    }
    @Test void metadataAndMissingInputsAreNotCleanPasses()throws Exception{
        var r=run("SELECT * FROM t","--soar-rewrite","star2columns");
        assertEquals(0,r.exit,r.err);assertEquals("METADATA_REQUIRED",json.readTree(r.out).at("/items/0/rewriteSteps/0/reasonCode").asText());
        assertEquals("NO_SAMPLE",json.readTree(run(null,"--soar-rewrite","alwaystrue").out).at("/items/0/rewrite/reasonCode").asText());
        assertEquals(2,run("SELECT 1","--soar-rewrite","typo").exit);
    }

    @Test void indexHintsAreBoundSingleColumnReadSideHypothesesNotRewrites()throws Exception{
        for(String sql:List.of("SELECT c FROM tab WHERE k=99","UPDATE tab SET c=99 WHERE k=99")){
            var r=run(sql,"--soar-index-advice");assertEquals(0,r.exit,r.err);
            var item=json.readTree(r.out).at("/items/0");var suggestion=item.at("/indexAdvice/suggestions/0");
            assertEquals("tab",suggestion.path("table").asText());assertEquals("k",suggestion.at("/columns/0").asText());
            assertEquals("SCHEMA_UNVERIFIED",suggestion.path("status").asText());assertFalse(suggestion.path("executed").asBoolean(true));
            var span=suggestion.at("/locations/0/span");assertEquals("k",sql.substring(span.path("start").asInt(),span.path("end").asInt()));
            assertTrue(item.path("candidates").isEmpty());
        }
        assertEquals("NO_INDEX_HINT",json.readTree(run("INSERT INTO tab(c) VALUES (7)","--soar-index-advice").out).at("/items/0/indexAdvice/reasonCode").asText());
        assertEquals("NO_SAMPLE",json.readTree(run(null,"--soar-index-advice").out).at("/items/0/indexAdvice/reasonCode").asText());
    }

    @Test void offlineIndexPreviewUsesConfiguredPrefixAndNeverClaimsNameAvailability()throws Exception{
        Path config=dir.resolve("index.json");
        json.writeValue(config.toFile(),Map.of("index-prefix","ix_"));
        for(String sql:List.of("SELECT id FROM tasks WHERE state='private_status'","UPDATE tasks SET id=7 WHERE state='private_status'")){
            var r=run(sql,"--soar-index-advice","--soar-config",config.toString());
            assertEquals(0,r.exit,r.err);var hint=json.readTree(r.out).at("/items/0/indexAdvice/suggestions/0");
            assertEquals("ALTER TABLE `tasks` ADD INDEX `ix_state` (`state`)",hint.path("ddlPreview").asText());
            assertEquals("NAME_NOT_CATALOG_CHECKED",hint.path("nameStatus").asText());
            assertFalse(r.out.contains("private_status"));assertFalse(hint.path("executed").asBoolean(true));
        }
        json.writeValue(config.toFile(),Map.of("index-prefix","PRIM"));
        var fallback=json.readTree(run("SELECT id FROM tasks WHERE ary=1","--soar-index-advice","--soar-config",config.toString()).out)
                .at("/items/0/indexAdvice/suggestions/0");
        assertEquals("PREFERRED_NAME_NOT_REPRESENTABLE",fallback.path("nameStatus").asText());
        assertEquals("ALTER TABLE `tasks` ADD INDEX (`ary`)",fallback.path("ddlPreview").asText());
        json.writeValue(config.toFile(),Map.of("max-index-cols-count",0));
        var disabled=json.readTree(run("SELECT id FROM tasks WHERE state=1","--soar-index-advice","--soar-config",config.toString()).out)
                .at("/items/0/indexAdvice");
        assertEquals("INDEX_COLUMN_BUDGET_ZERO",disabled.path("reasonCode").asText());
        assertTrue(disabled.path("suggestions").isEmpty());
    }
    @Test void perRunPolicyUsesFixedNamesAndNeverLeaksBetweenRequests()throws Exception{
        Path file=dir.resolve("rules.json");
        Files.writeString(file,"{\"max-in-count\":2,\"allow-engines\":[\"MyISAM\"],\"spaghetti-query-length\":0}");
        var opt=new String[]{"--soar-config",file.toString()};
        String sql="SELECT c FROM t WHERE c IN (1,2,3)";
        var in=run(sql,opt);assertEquals(0,in.exit(),in.err());
        var findings=json.readTree(in.out).at("/items/0/findings");assertTrue(findings.toString().contains("ARG.005"));
        assertTrue(findings.toString().contains("CLA.012"));assertFalse(run(sql).out.contains("ARG.005"));
        assertFalse(run("SELECT c FROM t WHERE c IN (1,2)",opt).out.contains("ARG.005"));
        assertFalse(run("CREATE TABLE t(c INT) ENGINE=MyISAM",opt).out.contains("TBL.002"));
        assertTrue(run("CREATE TABLE t(c INT) ENGINE=InnoDB",opt).out.contains("TBL.002"));
        for(String invalid:List.of("{\"max-in-count\":-1}","{\"max-in-count\":2,\"max-in-count\":3}",
                                  "{\"max-in-count\":2.5}","{\"allow-engines\":false}","{\"typo\":1}")){
            Files.writeString(file,invalid);assertEquals(2,run(sql,opt).exit,invalid);
        }
    }

    @Test void blacklistPreservesRankButStopsAllAnalysisBeforeReadingSql()throws Exception{
        var cfg=dir.resolve("blacklist.json");
        Files.writeString(cfg,"{\"blacklist\":[\"^FiXtU(r|R)e$\"]}");
        var r=run("SELECT * FROM t WHERE a=7","--soar-config",cfg.toString(),"--soar-index-advice","--soar-rewrite","delimiter");
        assertEquals(0,r.exit,r.err);var i=json.readTree(r.out).at("/items/0");
        assertEquals(1,i.path("rank").intValue());
        for(String key:List.of("diagnosis","rewrite","verification","indexAdvice"))assertEquals("BLACKLISTED_FINGERPRINT",i.at("/"+key+"/reasonCode").asText());
        assertTrue(i.path("findings").isEmpty());assertTrue(i.path("candidates").isEmpty());assertFalse(r.out.contains("FiXtU"));
        Files.writeString(cfg,"{\"blacklist\":[\"^\"]}");
        assertNotEquals("BLACKLISTED_FINGERPRINT",json.readTree(run("SELECT * FROM t","--soar-config",cfg.toString()).out).at("/items/0/diagnosis/reasonCode").asText());
    }
}
