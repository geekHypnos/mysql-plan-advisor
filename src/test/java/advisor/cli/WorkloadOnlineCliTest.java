package advisor.cli;

import advisor.mysql.BorrowedConnectionTest.Fake;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadOnlineCliTest {
    @TempDir Path dir;
    int explainErrno;
    String sourceDoubleQuotes;
    List<String> starColumns=List.of();
    String sourceSchema="source",actualDatabase="clone",grants="GRANT SELECT ON fixture.* TO reader@%";
    static final ObjectMapper JSON=new ObjectMapper();
    record Result(int exit,JsonNode report,String err){}
    Result run(String mode,Fake f,String sql,boolean attest,List<String> submitted,Path privatePath,String... extra)throws Exception{
        var d=JSON.createObjectNode();var c=d.putArray("classes").addObject().put("attribute","fingerprint").put("checksum","AB")
            .put("query_count",1).put("fingerprint","select ?");
        c.putObject("metrics").putObject("Query_time").put("sum","1");c.putObject("example").put("query",sql).put("as_select","SENTINEL");
        c.putArray("tables").addObject().put("create","SENTINEL").put("status","SENTINEL");
        var pf=new WorkloadTarget("jdbc:mysql://localhost/clone","reader",sourceSchema,Map.of("AB",
            new WorkloadTarget.Attestation(sourceSchema,WorkloadTarget.sha(attest?sql:"different"))));
        var input=dir.resolve("digest.json");var profile=dir.resolve("profile.json");JSON.writeValue(input.toFile(),d);var profileJson=JSON.valueToTree(pf);
        if(sourceDoubleQuotes!=null)((com.fasterxml.jackson.databind.node.ObjectNode)profileJson.at("/samples/AB")).put("doubleQuotes",sourceDoubleQuotes);
        JSON.writeValue(profile.toFile(),profileJson);
        List<String> args=new ArrayList<>(List.of("workload","--digest",input.toString(),"--target-profile",profile.toString(),
            "--mode",mode,"--format","json","--password-stdin","--isolated-readonly"));
        if(privatePath!=null)args.addAll(List.of("--include-sql","--private-report",privatePath.toString()));
        var out=new StringWriter();var err=new StringWriter();
        args.addAll(List.of(extra));
        int exit=Main.run(args.toArray(String[]::new),new StringReader("x\n"),new PrintWriter(out,true),new PrintWriter(err,true),(u,n,p)->{
            assertEquals(pf.url(),u);assertEquals("reader",n);assertEquals("x",p);submitted.add("OPEN");
            var base=f.connection();
            return WorkloadCompareTest.proxy(Connection.class,(o,m,a)->{
                try{
                    Object val=m.invoke(base,a);
                    if(m.getName().equals("createStatement"))return WorkloadCompareTest.proxy(Statement.class,(unused,method,params)->{
                        if(method.getName().equals("setQueryTimeout"))return null;
                        if(params!=null && params.length>0 && params[0] instanceof String text){
                            submitted.add(text);
                            if(text.equals("SELECT DATABASE(), CURRENT_USER()"))return WorkloadCompareTest.row(actualDatabase,"reader@%");
                            if(text.equals("SHOW GRANTS FOR CURRENT_USER()"))return WorkloadCompareTest.row(grants);
                            if(text.equals("SELECT * FROM `t` LIMIT 0") && !starColumns.isEmpty()){
                                var md=WorkloadCompareTest.proxy(ResultSetMetaData.class,(obj,call,values)->switch(call.getName()){
                                    case "getColumnCount"->starColumns.size();
                                    case "getColumnLabel"->starColumns.get((Integer)values[0]-1);
                                    default->throw new AssertionError(call);
                                });
                                return WorkloadCompareTest.proxy(ResultSet.class,(obj,call,values)->switch(call.getName()){
                                    case "getMetaData"->md;
                                    case "close"->null;
                                    default->throw new AssertionError(call);
                                });
                            }
                            if(text.equals("SHOW INDEX FROM `clone`.`t`")){
                                var names=List.of("idx_id").iterator();
                                return WorkloadCompareTest.proxy(ResultSet.class,(obj,call,values)->switch(call.getName()){
                                    case "next" -> names.hasNext();
                                    case "getString" -> {assertEquals("Key_name",values[0]);yield names.next();}
                                    case "close" -> null;
                                    default -> throw new AssertionError(call);
                                });
                            }
                            if(explainErrno!=0 && text.startsWith("EXPLAIN FORMAT=JSON "))throw new SQLException("fixture-secret","HY000",explainErrno);
                            if(text.startsWith("SET SESSION "))return false;
                        }
                        try{return method.invoke(val,params);}catch(InvocationTargetException e){throw e.getCause();}
                    });
                    return val;
                }catch(InvocationTargetException e){throw e.getCause();}
            });
        });
        return new Result(exit,out.toString().isBlank()?null:JSON.readTree(out.toString()),err.toString());
    }
    @Test void explainExecutionFailureIsStageSpecificAndTimeoutWins()throws Exception{
        var q="SELECT id FROM t";
        for(int errno:List.of(1142,1064,3024)){
            explainErrno=errno;var sent=new ArrayList<String>();
            var r=run("analyze",new Fake(),q,true,sent,null);var row=r.report().at("/items/0");
            assertEquals(1,r.exit());assertFalse(row.has("originalPlan"));assertFalse(sent.contains(q));
            assertFalse(row.toString().contains("fixture-secret"));
            if(errno==3024){
                assertEquals("TIMEOUT",row.at("/verification/reasonCode").asText());
                assertFalse(row.at("/diagnosis").has("upstreamCode"));
            }else{
                assertEquals("ERR.002",row.at("/diagnosis/upstreamCode").asText());
                assertEquals(errno,row.at("/diagnosis/mysqlErrno").asInt());
                assertEquals(errno==1142?"EXPLAIN_PERMISSION_DENIED":"EXPLAIN_SERVER_REJECTED",row.at("/diagnosis/reasonCode").asText());
            }
        }
    }
    @Test void noExplainCodeBeforeAnExplainWasSubmitted()throws Exception{
        explainErrno=1142;var sent=new ArrayList<String>();
        var invalid=run("analyze",new Fake(),"SELECT id FROM t WHERE id=?",true,sent,null);
        assertEquals("UNBOUND_PARAMETER",invalid.report().at("/items/0/verification/reasonCode").asText());
        assertFalse(invalid.report().toString().contains("ERR.002"));assertTrue(sent.isEmpty());
        actualDatabase="different";
        var target=run("analyze",new Fake(),"SELECT id FROM t",true,sent,null);
        assertEquals(1,target.exit());assertFalse(target.report().toString().contains("ERR.002"));
        assertTrue(sent.stream().noneMatch(sql->sql.startsWith("EXPLAIN")));
    }
    @Test void collationErrorKeepsDictionaryEvidenceWithoutAPlanOrExecutingSample()throws Exception{
        var f=new Fake();String q="SELECT a FROM t WHERE a=b";
        f.columnRows=List.of(new String[]{"a","varchar","YES",null,null,null,null,null,null,null,"utf8mb4","utf8mb4_general_ci"},
                new String[]{"b","varchar","YES",null,null,null,null,null,null,null,"utf8mb4","utf8mb4_unicode_ci"});
        explainErrno=1267;
        var sent=new ArrayList<String>();var r=run("analyze",f,q,true,sent,null);
        assertEquals(1,r.exit());var row=r.report().at("/items/0");
        assertEquals("EXPLAIN_COLLATION_CONFLICT",row.at("/diagnosis/reasonCode").asText());
        assertEquals(1267,row.at("/diagnosis/mysqlErrno").asInt());
        assertEquals("ERR.002",row.at("/diagnosis/upstreamCode").asText());
        assertTrue(row.path("findings").findValuesAsText("code").contains("ARG.003"));
        assertTrue(row.path("findings").toString().contains("utf8mb4_unicode_ci"));
        assertFalse(row.has("originalPlan"));assertFalse(row.has("measurement"));assertFalse(sent.contains(q));
        assertFalse(row.toString().contains("fixture-secret"));
        f.tableDefinition="CREATE TEMPORARY TABLE t(a int,b int)";
        assertFalse(run("analyze",f,q,true,sent,null).report().at("/items/0/findings").findValuesAsText("code").contains("ARG.003"));
        f.queries.clear();explainErrno=1142;assertEquals(1,run("analyze",f,q,true,sent,null).exit());
        assertTrue(f.queries.stream().noneMatch(v->v.contains("information_schema.")||v.startsWith("SHOW CREATE TABLE")));
    }
    @Test void metadataOnlyRulesCannotBypassAdmissionOrTriggerExecution()throws Exception{
        var having="SELECT k,COUNT(*) FROM t GROUP BY k HAVING k IN (1,2)";
        for(var scenario:List.of(
                List.of("countstar","SELECT COUNT(k) FROM t GROUP BY 1","analyze","AGGREGATE_GROUP_ORDINAL"),
                List.of("countstar","SELECT COUNT(m.k) FROM t GROUP BY 1","analyze","UNRESOLVED_COUNT_QUALIFIER"),
                List.of("having",having.replace("1,2","?,2"),"analyze","UNBOUND_PARAMETER"),
                List.of("having",having+" FOR UPDATE","analyze","UNSUPPORTED_ONLINE_SHAPE"),
                List.of("distinctstar","SELECT DISTINCT * FROM other.t","analyze","UNSUPPORTED_ONLINE_SHAPE"),
                List.of("having",having,"compare","UNSUPPORTED_ONLINE_SHAPE"))){
            var sent=new ArrayList<String>();var result=run(scenario.get(2),new Fake(),scenario.get(1),true,sent,null,"--soar-rewrite",scenario.get(0));
            assertEquals(0,result.exit());assertEquals(scenario.get(3),result.report().at("/items/0/verification/reasonCode").asText());
            assertTrue(sent.isEmpty(),sent::toString);
        }
        var sent=new ArrayList<String>();
        var missing=run("analyze",new Fake(),having,false,sent,null,"--soar-rewrite","having");
        assertEquals("SAMPLE_NOT_CONFIRMED",missing.report().at("/items/0/rewrite/reasonCode").asText());assertTrue(sent.isEmpty());
        grants="GRANT SELECT, UPDATE ON fixture.* TO reader@%";
        var denied=run("analyze",new Fake(),having,true,sent,null,"--soar-rewrite","having");
        assertEquals("TARGET_NOT_READ_ONLY",denied.report().at("/items/0/verification/reasonCode").asText());
        assertEquals(List.of("OPEN","SELECT DATABASE(), CURRENT_USER()","SHOW GRANTS FOR CURRENT_USER()"),sent);
    }
    @Test void insertColumnsUsesOnlyAttestedLocalRowTypes()throws Exception{
        var f=new Fake();f.tableDefinition="CREATE TABLE t(a INT,b INT) ENGINE=InnoDB";
        starColumns=List.of("a","b");var sent=new ArrayList<String>();
        for(String q:List.of("INSERT INTO t VALUES (1,2),(3,4)","REPLACE INTO t SELECT x.* FROM t x")){
            sent.clear();var privateReport=dir.resolve(q.substring(0,3)+".json");
            var r=run("analyze",f,q,true,sent,privateReport,"--soar-rewrite","insertcolumns");
            assertEquals(0,r.exit(),r.err());assertEquals("REWRITE_METADATA_ONLY",r.report.at("/items/0/verification/reasonCode").asText());
            assertEquals(q.replace("INTO t","INTO t (`a`, `b`)"),JSON.readTree(privateReport.toFile()).at("/items/0/_private/rewriteVersions/0").asText());
            assertEquals(List.of("OPEN","SELECT DATABASE(), CURRENT_USER()","SHOW GRANTS FOR CURRENT_USER()",
                    "SET SESSION TRANSACTION READ ONLY","SET SESSION max_execution_time=5000","SHOW CREATE TABLE `t`","SELECT * FROM `t` LIMIT 0"),sent);
        }
        for(String q:List.of("INSERT INTO other.t VALUES (1,2)","REPLACE INTO t SELECT a,b FROM other.u",
                "INSERT INTO t VALUES (?,2)","INSERT INTO t VALUES(1,2) ON DUPLICATE KEY UPDATE b=2",
                "INSERT INTO t SELECT a,b FROM t UNION ALL SELECT a,b FROM other.u")){
            sent.clear();run("analyze",f,q,true,sent,null,"--soar-rewrite","insertcolumns");
            assertTrue(sent.isEmpty(),sent::toString);
        }
        sent.clear();var mismatch=run("analyze",f,"INSERT INTO t VALUES (1)",true,sent,null,"--soar-rewrite","insertcolumns");
        var step=mismatch.report.at("/items/0/rewriteSteps/0");
        assertEquals("RULE_PRECONDITION_NOT_MET",step.path("reasonCode").asText());assertTrue(step.path("explanation").asText().contains("列数"));
        f.tableDefinition="CREATE TEMPORARY TABLE t(a INT,b INT)";
        sent.clear();var shadow=run("analyze",f,"REPLACE INTO t VALUES (1,2)",true,sent,null,"--soar-rewrite","insertcolumns");
        assertTrue(shadow.report.at("/items/0/candidates").isEmpty());assertEquals("SHOW CREATE TABLE `t`",sent.getLast());
        sent.clear();run("compare",f,"INSERT INTO t VALUES (1,2)",true,sent,null,"--soar-rewrite","insertcolumns");
        assertTrue(sent.isEmpty());
    }
    @Test void writeProjectionSharesOneSnapshotAndUsesVersionedEvidence()throws Exception{
        var f=new Fake();f.tableDefinition="CREATE TABLE t(a INT,b INT) ENGINE=InnoDB";
        starColumns=List.of("a","b");
        for(var verb:List.of("INSERT","REPLACE")){
            var sent=new ArrayList<String>();var file=dir.resolve(verb+".json");
            var sql=verb+" INTO t SELECT x.* FROM t x WHERE x.a=4719 UNION ALL SELECT y.* FROM t y";
            var r=run("analyze",f,sql,true,sent,file,"--soar-rewrite","insertcolumns,star2columns");
            assertEquals(0,r.exit(),r.err());
            var row=r.report.at("/items/0");
            assertEquals("REWRITE_METADATA_ONLY",row.at("/verification/reasonCode").asText());
            assertFalse(row.has("_private")||row.has("originalPlan")||row.has("measurement")||row.toString().contains("4719"));
            var steps=row.path("rewriteSteps");
            assertEquals(List.of("star2columns","insertcolumns"),steps.findValuesAsText("rule"));
            assertEquals(List.of("CANDIDATE_GENERATED","CANDIDATE_GENERATED"),steps.findValuesAsText("reasonCode"));
            assertEquals("/rewriteVersions/0",steps.at("/1/inputSource").asText());
            var versions=JSON.readTree(file.toFile()).at("/items/0/_private/rewriteVersions");
            String first=sql.replace("x.*","`x`.`a`, `x`.`b`").replace("y.*","`y`.`a`, `y`.`b`");
            assertEquals(first,versions.get(0).asText());
            assertEquals(first.replace("INTO t","INTO t (`a`, `b`)"),versions.get(1).asText());
            assertEquals(List.of("x.*","y.*"),steps.at("/0/locations").findValues("start").stream()
                    .map(a->sql.substring(a.asInt(),a.asInt()+3)).toList());
            assertEquals(List.of("OPEN","SELECT DATABASE(), CURRENT_USER()","SHOW GRANTS FOR CURRENT_USER()",
                    "SET SESSION TRANSACTION READ ONLY","SET SESSION max_execution_time=5000","SHOW CREATE TABLE `t`","SELECT * FROM `t` LIMIT 0"),sent);
        }
    }
    @Test void writeSourceOnlyAndNoStarFallbackStayIndependent()throws Exception{
        var f=new Fake();f.tableDefinition="CREATE TABLE t(a INT,b INT) ENGINE=InnoDB";starColumns=List.of("a","b");
        var sent=new ArrayList<String>();var file=dir.resolve("star-write.json");
        String q="INSERT INTO t(b,a) SELECT * FROM t";
        var r=run("analyze",f,q,true,sent,file,"--soar-rewrite","star2columns");
        assertEquals("REWRITE_METADATA_ONLY",r.report.at("/items/0/verification/reasonCode").asText());
        assertEquals(q.replace("*","`t`.`a`, `t`.`b`"),JSON.readTree(file.toFile()).at("/items/0/_private/rewriteVersions/0").asText());
        for(String tail:List.of("SELECT a,b FROM t","VALUES (1,2)")){
            sent.clear();var result=run("analyze",f,"REPLACE INTO t "+tail,true,sent,null,"--soar-rewrite","star2columns,insertcolumns");
            var steps=result.report.at("/items/0/rewriteSteps");
            assertEquals(List.of("RULE_PRECONDITION_NOT_MET","CANDIDATE_GENERATED"),steps.findValuesAsText("reasonCode"));
            assertEquals(0,steps.at("/1/inputVersion").asInt(-1));
        }
    }
    @Test void writeProjectionFailsClosedBeforeOrDuringMetadataReview()throws Exception{
        var f=new Fake();f.tableDefinition="CREATE TABLE t(a INT,b INT) ENGINE=InnoDB";starColumns=List.of("a","b");
        var sent=new ArrayList<String>();var rules="star2columns,insertcolumns";
        for(var q:List.of("INSERT INTO other.t SELECT * FROM t","REPLACE INTO t SELECT * FROM other.t",
                "INSERT INTO t SELECT * FROM t UNION ALL SELECT * FROM other.t","INSERT INTO t SELECT * FROM t WHERE a=?",
                "INSERT INTO t SELECT * FROM t FOR UPDATE","INSERT INTO t SELECT * FROM t; SELECT 1",
                "INSERT INTO t SELECT * FROM t ON DUPLICATE KEY UPDATE b=2","INSERT INTO t SELECT * FROM t /*+ hint */")){
            run("analyze",f,q,true,sent,null,"--soar-rewrite",rules);
            assertTrue(sent.isEmpty(),q+sent);
        }
        var sql="REPLACE INTO t SELECT * FROM t";
        run("analyze",f,sql,false,sent,null,"--soar-rewrite",rules);
        run("compare",f,sql,true,sent,null,"--soar-rewrite",rules);
        assertTrue(sent.isEmpty());
        for(String bad:List.of("INSERT INTO t SELECT *,1 FROM t","INSERT INTO t(a) SELECT * FROM t",
                "INSERT INTO t SELECT * FROM t UNION ALL SELECT a FROM t")){
            var r=run("analyze",f,bad,true,sent,null,"--soar-rewrite",rules);
            var row=r.report.at("/items/0");assertTrue(row.path("candidates").isEmpty(),bad);
            assertTrue(row.path("rewriteSteps").toString().contains("列数"),bad);
        }
        sent.clear();f.tableDefinition="CREATE TEMPORARY TABLE t(a INT,b INT)";
        var row=run("analyze",f,sql,true,sent,null,"--soar-rewrite",rules).report.at("/items/0");
        assertTrue(row.path("candidates").isEmpty());assertEquals("SHOW CREATE TABLE `t`",sent.getLast());
        assertEquals(2,row.path("rewriteSteps").size());
    }
    @Test void localUnionCanReturnBothIndexAndProjectionAdvice()throws Exception{
        String q="SELECT * FROM t WHERE id=314 UNION ALL SELECT * FROM t WHERE id=315";
        var sent=new ArrayList<String>();starColumns=List.of("id");
        var r=run("analyze",new Fake(),q,true,sent,null,"--soar-index-advice","--soar-rewrite","star2columns");
        var row=r.report.at("/items/0");
        assertEquals("CANDIDATE_GENERATED",row.at("/rewriteSteps/0/reasonCode").asText());
        assertTrue(row.at("/catalogIndexAdvice/tables/0/combinedDdlPreview").asText().contains("ADD INDEX"));
        assertEquals("INDEX_AND_REWRITE_METADATA_ONLY",row.at("/verification/reasonCode").asText());
        assertFalse(sent.stream().anyMatch(s->s.startsWith("EXPLAIN")||s.contains("314")||s.contains("315")));
        sent.clear();run("analyze",new Fake(),q.replace("315","?"),true,sent,null,"--soar-index-advice","--soar-rewrite","star2columns");
        assertTrue(sent.isEmpty());
    }
    @Test void noWildcardDoesNotDiscardIndependentlyAdmittedIndexes()throws Exception{
        String q="SELECT id FROM t WHERE id=314 UNION ALL SELECT id FROM t WHERE id=315";
        var sent=new ArrayList<String>();var r=run("analyze",new Fake(),q,true,sent,null,
                "--soar-index-advice","--soar-rewrite","star2columns");
        var row=r.report.at("/items/0");assertEquals(0,r.exit(),r.err());
        assertEquals("INDEX_METADATA_ONLY",row.at("/verification/reasonCode").asText());
        assertTrue(row.at("/catalogIndexAdvice/tables/0/combinedDdlPreview").asText().contains("ADD INDEX"));
        assertEquals("RULE_PRECONDITION_NOT_MET",row.at("/rewriteSteps/0/reasonCode").asText());
        assertEquals("当前投影没有需要展开的星号。",row.at("/rewriteSteps/0/explanation").asText());
        assertFalse(sent.stream().anyMatch(s->s.startsWith("EXPLAIN")||s.endsWith("LIMIT 0")||s.contains("314")));
    }
    @Test void indexAdmissionDoesNotAuthorizeMetadataForAnUnpreparedRewriteSequence()throws Exception{
        String q="SELECT COUNT(id) n FROM t WHERE id=314 UNION ALL SELECT COUNT(id) n FROM t WHERE id=315";
        var sent=new ArrayList<String>();var r=run("analyze",new Fake(),q,true,sent,null,
                "--soar-index-advice","--soar-rewrite","countstar,having");
        var row=r.report.at("/items/0");assertEquals(0,r.exit(),r.err());
        assertEquals("INDEX_METADATA_ONLY",row.at("/verification/reasonCode").asText());
        assertEquals("METADATA_REQUIRED",row.at("/rewriteSteps/1/reasonCode").asText());
        assertFalse(sent.stream().anyMatch(s->s.contains("LIMIT 0")||s.contains("314")||s.contains("315")));
        for(var bad:List.of(q.replace("315","?"),q.replace("315","315 FOR UPDATE"),q.replace("FROM t","FROM other.t"))){
            sent.clear();run("analyze",new Fake(),bad,true,sent,null,"--soar-index-advice","--soar-rewrite","countstar,having");
            assertTrue(sent.isEmpty(),sent::toString);
        }
    }
    @Test void unsupportedIndexShapeDoesNotHideAWildcardRewrite()throws Exception{
        String q="SELECT DISTINCT x.* FROM t x JOIN t y ON x.id=y.id";
        var sent=new ArrayList<String>();starColumns=List.of("id");
        var r=run("analyze",new Fake(),q,true,sent,null,"--soar-index-advice","--soar-rewrite","star2columns");
        var row=r.report.at("/items/0");assertEquals("CANDIDATE_GENERATED",row.at("/rewriteSteps/0/reasonCode").asText());
        assertEquals("UNSUPPORTED_INDEX_READ_SHAPE",row.at("/catalogIndexAdvice/reasonCode").asText());
        assertEquals("REWRITE_METADATA_ONLY",row.at("/verification/reasonCode").asText());
    }
    @Test void insertSourceAndTargetReviewsStaySeparatedWhenRequestedTogether()throws Exception{
        String q="INSERT INTO t SELECT id FROM t WHERE id=314";
        var sent=new ArrayList<String>();starColumns=List.of("id");
        var r=run("analyze",new Fake(),q,true,sent,null,"--soar-index-advice","--soar-rewrite","insertcolumns");
        var row=r.report.at("/items/0");
        assertEquals("INDEX_AND_REWRITE_METADATA_ONLY",row.at("/verification/reasonCode").asText());
        assertEquals("CANDIDATE_GENERATED",row.at("/rewriteSteps/0/reasonCode").asText());
        assertTrue(row.at("/catalogIndexAdvice/tables/0/combinedDdlPreview").asText().contains("ADD INDEX"));
        assertTrue(sent.stream().noneMatch(s->s.startsWith("INSERT")||s.startsWith("EXPLAIN")||s.contains("314")));
    }
    @Test void insertChainAndIndexReviewNeverExecuteTheWriteOrSource()throws Exception{
        String q="INSERT INTO t SELECT * FROM t WHERE id=314";
        var sent=new ArrayList<String>();starColumns=List.of("id");
        var r=run("analyze",new Fake(),q,true,sent,null,"--soar-index-advice","--soar-rewrite","insertcolumns,star2columns");
        var row=r.report.at("/items/0");
        assertEquals("INDEX_AND_REWRITE_METADATA_ONLY",row.at("/verification/reasonCode").asText());
        assertEquals(List.of("star2columns","insertcolumns"),row.path("rewriteSteps").findValuesAsText("rule"));
        assertEquals(List.of("CANDIDATE_GENERATED","CANDIDATE_GENERATED"),row.path("rewriteSteps").findValuesAsText("reasonCode"));
        assertTrue(row.at("/catalogIndexAdvice/tables/0/combinedDdlPreview").asText().contains("ADD INDEX"));
        assertTrue(sent.stream().noneMatch(s->s.startsWith("INSERT")||s.startsWith("EXPLAIN")||s.contains("314")));
    }
    @Test void localWildcardReportsServerColumnOrderWithoutExplainingTheSample()throws Exception{
        String q="SELECT DISTINCT x.* FROM t x JOIN t y ON x.id=y.id";
        var f=new Fake();f.tableDefinition="CREATE TABLE t(sort_key INT,id INT) ENGINE=InnoDB";
        var sent=new ArrayList<String>();starColumns=List.of("sort_key","id");var privateReport=dir.resolve("star.json");
        var r=run("analyze",f,q,true,sent,privateReport,"--soar-rewrite","star2columns");
        assertEquals(0,r.exit(),r.err());assertEquals("REWRITE_METADATA_ONLY",r.report.at("/items/0/verification/reasonCode").asText());
        assertEquals(q.replace("x.*","`x`.`sort_key`, `x`.`id`"),JSON.readTree(privateReport.toFile()).at("/items/0/_private/rewriteVersions/0").asText());
        assertEquals(List.of("OPEN","SELECT DATABASE(), CURRENT_USER()","SHOW GRANTS FOR CURRENT_USER()",
                "SET SESSION TRANSACTION READ ONLY","SET SESSION max_execution_time=5000","SHOW CREATE TABLE `t`","SELECT * FROM `t` LIMIT 0"),sent);
    }
    @Test void membershipCanUseDictionaryWithoutSubmittingEitherSelect()throws Exception{
        String q="SELECT DISTINCT o.id FROM t o WHERE o.id IN (SELECT i.id FROM t i)";
        var f=new Fake();f.tableDefinition="CREATE TABLE t(id INT NOT NULL, PRIMARY KEY(id)) ENGINE=InnoDB";
        var sent=new ArrayList<String>();
        var r=run("analyze",f,q,true,sent,null,"--soar-rewrite","sub2join");
        assertEquals(0,r.exit(),r.err());assertEquals("CANDIDATE_GENERATED",r.report.at("/items/0/rewriteSteps/0/reasonCode").asText());
        assertEquals(List.of("OPEN","SELECT DATABASE(), CURRENT_USER()","SHOW GRANTS FOR CURRENT_USER()",
                "SET SESSION TRANSACTION READ ONLY","SET SESSION max_execution_time=5000","SHOW CREATE TABLE `t`"),sent);
        f.tableDefinition="CREATE TEMPORARY TABLE t(id INT NOT NULL, PRIMARY KEY(id)) ENGINE=InnoDB";
        sent.clear();var shadow=run("analyze",f,q,true,sent,null,"--soar-rewrite","sub2join");
        assertTrue(shadow.report.at("/items/0/candidates").isEmpty());
        assertEquals("SHOW CREATE TABLE `t`",sent.getLast());
        sent.clear();run("analyze",f,q,false,sent,null,"--soar-rewrite","sub2join");
        assertTrue(sent.isEmpty());
        for(var denied:List.of(q.replace("FROM t i","FROM elsewhere.t i"),q.replace("FROM t o","FROM elsewhere.t o"),
                q.replace("i.id FROM","? FROM"),q+" FOR UPDATE",q+"; SELECT 1")){
            sent.clear();run("analyze",f,denied,true,sent,null,"--soar-rewrite","sub2join");
            assertTrue(sent.isEmpty(),sent::toString);
        }
        sent.clear();run("compare",f,q,true,sent,null,"--soar-rewrite","sub2join");
        assertTrue(sent.isEmpty(),sent::toString);
    }
    @Test void schemaInventoryCannotBypassSampleAdmissionOrReadScope()throws Exception{
        var sent=new ArrayList<String>();
        var r=run("analyze",new Fake(),"SELECT id FROM t WHERE id=?",true,sent,null,"--soar-schema-index-page","1");
        assertTrue(sent.isEmpty());assertEquals("NO_ADMITTED_TARGET",r.report.at("/schemaIndexReview/reasonCode").asText());
        var invalid=run("analyze",new Fake(),"SELECT id FROM t",true,sent,null,"--soar-schema-index-page","33");
        assertEquals(2,invalid.exit);assertTrue(sent.isEmpty());
        var wrong=run("compare",new Fake(),"SELECT id FROM t",true,sent,null,"--soar-schema-index-page","1");
        assertEquals(2,wrong.exit);assertTrue(sent.isEmpty());
    }
    @Test void explicitCompareCannotSwitchAWritingSampleOrAnUnboundedOrderedSampleIntoExecution()throws Exception{
        for(String sql:List.of("UPDATE t SET id=1","SELECT id FROM t ORDER BY id","SELECT id FROM t WHERE id=?")){
            var sent=new ArrayList<String>();
            var r=run("compare",new Fake(),sql,true,sent,null,"--soar-rewrite","or2in");
            assertEquals(0,r.exit(),r.err());assertTrue(sent.isEmpty(),sent::toString);
            assertTrue(Set.of("OFFLINE_AUDIT_ONLY","SOURCE_OUTSIDE_COMPARE_SHAPE","UNBOUND_PARAMETER").contains(r.report().at("/items/0/verification/reasonCode").asText()));
            assertFalse(r.report().at("/items/0").has("measurement"));
        }
    }
    @Test void untrustedTargetReturnsRuntimeFailureWithTheExactAdmissionReason() throws Exception{
        String sql="SELECT id FROM t WHERE YEAR(id)=2021";
        for(String reason:List.of("TARGET_IDENTITY_MISMATCH","TARGET_NOT_READ_ONLY")){
            actualDatabase=reason.equals("TARGET_IDENTITY_MISMATCH")?"unrelated":"clone";
            grants="GRANT SELECT, UPDATE ON fixture.* TO reader@%";
            var sent=new ArrayList<String>();var result=run("analyze",new Fake(),sql,true,sent,null);
            assertEquals(1,result.exit());assertEquals("",result.err());
            assertEquals(reason,result.report().at("/items/0/verification/reasonCode").asText());
            assertEquals(reason,result.report().at("/items/0/rewrite/reasonCode").asText());
            assertTrue(sent.stream().noneMatch(q->q.startsWith("EXPLAIN") || q.startsWith("SET SESSION") || q.equals(sql)));
        }
    }
    @Test void missingProofAndAsSelectCannotExecute()throws Exception{
        for(var sql:List.of("SELECT id FROM t","UPDATE t SET a=1","SELECT id FROM t WHERE id=?")){
            var submitted=new ArrayList<String>();var r=run("compare",new Fake(),sql,!sql.equals("SELECT id FROM t"),submitted,null);
            assertEquals(0,r.exit());assertTrue(submitted.isEmpty());assertNotEquals("OFFLINE_MODE",r.report().at("/items/0/verification/reasonCode").asText());
        }
    }
    @Test void analyzeAndOutOfWhitelistRetainGeneratedSqlWithoutSubmittingIt()throws Exception{
        for(String mode:List.of("compare","analyze")){
            String sql="SELECT id FROM t WHERE YEAR(id)=2021";var f=new Fake();f.expectedSql=sql;
            f.columnRows=Collections.singletonList(new String[]{"id","date","YES",null,null,null,null,null,null,null});
            var queries=new ArrayList<String>();var priv=dir.resolve(mode+".json");
            var r=run(mode,f,sql,true,queries,priv);assertEquals(0,r.exit(),r.err());
            var row=r.report().at("/items/0");assertEquals("CANDIDATE_GENERATED",row.at("/rewrite/reasonCode").asText(),row::toString);
            assertFalse(row.toString().contains("2021"));assertFalse(row.has("_private"));
            assertTrue(JSON.readTree(priv.toFile()).at("/items/0/_private/candidateSql/0").asText().contains("2021-01-01"));
            assertTrue(row.at("/originalPlan/0").has("path"));assertTrue(queries.contains("EXPLAIN FORMAT=JSON "+sql));
            assertFalse(queries.contains(sql));assertFalse(queries.toString().contains("SENTINEL"));
            assertEquals(mode.equals("compare")?"OUTSIDE_COMPARE_WHITELIST":"ANALYZE_ONLY",row.at("/verification/reasonCode").asText());
            var duplicate=new ArrayList<String>();assertEquals(2,run(mode,f,sql,true,duplicate,priv).exit());assertTrue(duplicate.isEmpty());
        }
    }
    @Test void attestedUpdateGetsOnlyTableDefinitionChecksInAnalyzeMode()throws Exception{
        var f=new Fake();f.tableDefinition="CREATE TABLE t(id INT PRIMARY KEY)";var queries=new ArrayList<String>();
        String sql="UPDATE t SET id=2 WHERE id=1";
        var r=run("analyze",f,sql,true,queries,null);assertEquals(0,r.exit());
        assertEquals("METADATA_ONLY",r.report().at("/items/0/diagnosis/reasonCode").asText());
        assertTrue(r.report().at("/items/0/findings").toString().contains("CLA.016"));
        assertTrue(queries.stream().anyMatch(q->q.startsWith("SHOW CREATE TABLE")));
        assertFalse(queries.contains(sql));assertFalse(queries.stream().anyMatch(q->q.startsWith("EXPLAIN ")));
    }
    @Test void likeOnlyReportsMissingKeyWhenTheSourceDefinitionProvesIt()throws Exception{
        for(boolean primary:List.of(true,false)){
            var f=new Fake();f.tableDefinition="CREATE TABLE src(id INT"+(primary?" PRIMARY KEY":"")+") ENGINE=InnoDB";
            String sql="CREATE TABLE dst LIKE src";var sent=new ArrayList<String>();var r=run("analyze",f,sql,true,sent,null);
            assertEquals(0,r.exit());var row=r.report().at("/items/0");
            assertEquals("METADATA_ONLY",row.at("/diagnosis/reasonCode").asText());
            assertEquals(!primary,row.path("findings").toString().contains("KEY.002"));
            assertFalse(sent.contains(sql));assertTrue(sent.stream().anyMatch(q->q.startsWith("SHOW CREATE TABLE")));
        }
    }
    @Test void noCandidateReportsActualFailedPrecondition()throws Exception{
        String sql="SELECT id FROM t WHERE YEAR(id)=2021";var f=new Fake();f.expectedSql=sql;
        var r=run("analyze",f,sql,true,new ArrayList<>(),null);
        assertEquals("PRECONDITION_NOT_MET",r.report().at("/items/0/rewrite/reasonCode").asText());
        assertTrue(r.report().at("/items/0/rewrite/explanation").asText().contains("INT"));
    }

    @Test void explicitSoarStepsUseAdmittedMetadataWithoutExecutingCandidates()throws Exception{
        String sql="SELECT id FROM t WHERE YEAR(id)=2021";var f=new Fake();f.expectedSql=sql;
        f.columnRows=Collections.singletonList(new String[]{"id","date","YES",null,null,null,null,null,null,null});
        var sent=new ArrayList<String>();var privateFile=dir.resolve("two-private.json");
        var r=run("analyze",f,sql,true,sent,privateFile,"--soar-rewrite","innull,delimiter");
        assertEquals(0,r.exit(),r.err());var item=r.report().at("/items/0");
        assertEquals("UPSTREAM_NO_OP",item.at("/rewriteSteps/0/reasonCode").asText());
        assertEquals("delimiter",item.at("/candidates/1/ruleCode").asText());
        assertEquals(sql+";",JSON.readTree(privateFile.toFile()).at("/items/0/_private/candidateSql/1").asText());
        assertFalse(sent.contains(sql));assertFalse(sent.contains(sql+";"));
        var rejected=new ArrayList<String>();var no=run("analyze",f,sql,false,rejected,null,"--soar-rewrite","star2columns");
        assertTrue(rejected.isEmpty());assertEquals("SAMPLE_NOT_CONFIRMED",no.report().at("/items/0/rewrite/reasonCode").asText());
    }

    @Test void doubleQuoteInterpretationMustComeFromTheIndependentProfile()throws Exception{
        String sql="SELECT id FROM t WHERE id=\"value\"";
        var sent=new ArrayList<String>();
        assertEquals("SOURCE_QUOTE_MODE_NOT_CONFIRMED",run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice").report().at("/items/0/verification/reasonCode").asText());assertTrue(sent.isEmpty());
        sourceDoubleQuotes="STRING_LITERAL";
        var row=run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice","--soar-index-sample-rows","2").report().at("/items/0");
        assertEquals("INDEX_METADATA_ONLY",row.at("/verification/reasonCode").asText(),row::toString);
        assertEquals("CATALOG_ONLY_ADMISSION",row.at("/indexSample/reasonCode").asText());
        assertTrue(sent.stream().anyMatch(q->q.contains("SHOW CREATE TABLE")));
        assertFalse(sent.stream().anyMatch(q->q.startsWith("EXPLAIN")||q.contains("value")||q.contains("START TRANSACTION")));
        for(String bad:List.of(sql+" FOR UPDATE",sql.replace("value","a'b"),sql.replace("value","a\"\"b"),sql.replace("value","a\\b"),sql+"'tail'",sql+";SELECT 1")){
            sent.clear();run("analyze",new Fake(),bad,true,sent,null,"--soar-index-advice");assertTrue(sent.isEmpty(),bad);
        }
        sourceDoubleQuotes="IDENTIFIER";sent.clear();
        assertEquals("QUOTED_IDENTIFIER_NOT_SUPPORTED",run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice").report().at("/items/0/verification/reasonCode").asText());assertTrue(sent.isEmpty());
    }

    @Test void qualifiedLocalIndexAdviceRequiresExactIdentityAndNeverExplains()throws Exception{
        sourceSchema="clone";
        var sql="SELECT x.id FROM clone.t x WHERE x.id IN (SELECT y.id FROM clone.t y WHERE y.id=1)";
        var sent=new ArrayList<String>();
        var row=run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice").report().at("/items/0");
        assertEquals("INDEX_METADATA_ONLY",row.at("/verification/reasonCode").asText());
        assertTrue(sent.contains("SHOW CREATE TABLE `clone`.`t`"),sent::toString);
        assertFalse(sent.stream().anyMatch(q->q.startsWith("EXPLAIN")||q.equals(sql)));
        assertEquals("id",row.at("/catalogIndexAdvice/tables/0/actions/0/columns/0").asText(),row::toString);
        sent.clear();var sample=run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice","--soar-index-sample-rows","2");
        assertEquals("CATALOG_ONLY_ADMISSION",sample.report().at("/items/0/indexSample/reasonCode").asText());
        assertFalse(sent.stream().anyMatch(q->q.contains("START TRANSACTION")||q.contains("DISTINCT ")));
        actualDatabase="other";sent.clear();
        run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice");
        assertFalse(sent.stream().anyMatch(q->q.contains("SHOW CREATE")||q.startsWith("EXPLAIN")));
        actualDatabase="clone";
        for(String bad:List.of(sql.replace("clone.t y","other.t y"),sql.replace("clone.t x","Clone.t x"),sql+" FOR UPDATE")){
            sent.clear();run("analyze",new Fake(),bad,true,sent,null,"--soar-index-advice");assertTrue(sent.isEmpty(),bad);
        }
        sent.clear();run("compare",new Fake(),sql,true,sent,null,"--soar-index-advice");assertTrue(sent.isEmpty());
        sent.clear();run("analyze",new Fake(),sql,false,sent,null,"--soar-index-advice");assertTrue(sent.isEmpty());
        sourceSchema="source";sent.clear();run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice");assertTrue(sent.isEmpty());
    }

    @Test void derivedAliasDoesNotHideItsPhysicalSourceFromTheCatalog()throws Exception{
        String sql="SELECT id FROM (SELECT id FROM t WHERE id=314) t";
        var db=new Fake();db.expectedSql=sql;var sent=new ArrayList<String>();
        var row=run("analyze",db,sql,true,sent,null,"--soar-index-advice").report().at("/items/0");
        assertTrue(row.has("originalPlan"));
        assertTrue(sent.stream().anyMatch(x->x.contains("SHOW CREATE TABLE") && x.contains("`t`")),sent::toString);
        assertEquals("CATALOG_CHECKED",row.at("/catalogIndexAdvice/reasonCode").asText(),row::toString);
        assertEquals("id",row.at("/catalogIndexAdvice/tables/0/actions/0/columns/0").asText());
    }

    @Test void ordinaryExplainDoesNotTurnUnknownCatalogIntoNoCandidate()throws Exception{
        String sql="SELECT id FROM t WHERE id=314";
        var shadow=new Fake();shadow.expectedSql=sql;shadow.tableDefinition="CREATE TEMPORARY TABLE t(id INT)";
        var sent=new ArrayList<String>();
        var item=run("analyze",shadow,sql,true,sent,null,"--soar-index-advice").report().at("/items/0");
        assertTrue(item.has("originalPlan"));assertEquals("PARTIAL_METADATA",item.at("/catalogIndexAdvice/reasonCode").asText());
        assertTrue(item.at("/catalogIndexAdvice/metadataWarningCount").asInt()>0);
        assertTrue(item.at("/catalogIndexAdvice/tables").isEmpty());
        assertFalse(sent.stream().anyMatch(x->x.contains("information_schema.")));
    }

    @Test void unsupportedExplainCanStillGetLocalSelectIndexReview()throws Exception{
        var sent=new ArrayList<String>();String sql="SELECT id FROM t WHERE id <=> 314";
        var r=run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice");
        var item=r.report().at("/items/0");
        assertEquals(0,r.exit(),r.err());assertEquals("INDEX_METADATA_ONLY",item.at("/verification/reasonCode").asText());
        assertTrue(item.at("/catalogIndexAdvice/tables/0/combinedDdlPreview").asText().contains("ADD INDEX `idx_id_2`"));
        assertFalse(item.has("measurement"));assertFalse(sent.stream().anyMatch(s->s.startsWith("EXPLAIN")||s.contains("314")));
        var shadow=new Fake();shadow.expectedSql=sql;shadow.tableDefinition="CREATE TEMPORARY TABLE t(id INT)";
        sent.clear();var partial=run("analyze",shadow,sql,true,sent,null,"--soar-index-advice").report().at("/items/0");
        assertEquals("PARTIAL_METADATA",partial.at("/catalogIndexAdvice/reasonCode").asText());
        assertEquals("PARTIAL",partial.at("/diagnosis/status").asText());assertFalse(sent.stream().anyMatch(s->s.contains("information_schema.")));
        for(String bad:List.of(sql.replace("314","?"),sql+" FOR UPDATE",sql+" UNION ALL SELECT id FROM other.u",
                "SELECT id FROM t WHERE id IN (SELECT id FROM other.u) AND id <=> 314",
                sql.replace("FROM t","FROM other.t"),sql+"; SELECT id FROM u")){
            sent.clear();run("analyze",new Fake(),bad,true,sent,null,"--soar-index-advice");assertTrue(sent.isEmpty(),bad);
        }
        sent.clear();run("analyze",new Fake(),sql,false,sent,null,"--soar-index-advice");assertTrue(sent.isEmpty());
        sent.clear();run("compare",new Fake(),sql,true,sent,null,"--soar-index-advice");assertTrue(sent.isEmpty());
    }
    @Test void projectedLobCountIsVisibleAndNotReportedAsAnExecutedAlter()throws Exception{
        var f=new Fake();f.tableDefinition="CREATE TABLE t(id INT, a TEXT, b BLOB)";
        var sent=new ArrayList<String>();String sql="ALTER TABLE t ADD c TEXT AFTER id";
        var r=run("analyze",f,sql,true,sent,null,"--soar-rule-policy");
        assertEquals(0,r.exit(),r.err());
        var h=java.util.stream.StreamSupport.stream(r.report().at("/items/0/findings").spliterator(),false)
                .filter(x->x.path("code").asText().equals("COL.007")).findFirst().orElseThrow();
        assertEquals(3,h.at("/locations/0/value").asInt());
        assertEquals(2,h.path("threshold").asInt());assertFalse(h.path("executedDdl").asBoolean(true));
        assertEquals("columns",h.at("/locations/0/unit").asText());
        assertFalse(sent.stream().anyMatch(s->s.startsWith("ALTER")||s.startsWith("EXPLAIN")));
    }
    @Test void fixedUpdateCallbackDistinguishesReadingTheKeyFromAssigningIt()throws Exception{
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var cases=java.nio.file.Files.readAllLines(java.nio.file.Path.of("benchmarks/business-sql/parity/direct/update-key.jsonl"));
        assertFalse(cases.isEmpty());
        for(var row:cases){
            var c=mapper.readTree(row);var sql=c.get("sql").asText();
            var f=new Fake();f.tableDefinition="CREATE TABLE t(id INT PRIMARY KEY,v INT, UNIQUE KEY uk_v(v))";
            var sent=new ArrayList<String>();var r=run("analyze",f,sql,true,sent,null,"--soar-rule-policy");
            assertEquals(0,r.exit(),r.err());
            var hits=java.util.stream.StreamSupport.stream(r.report().at("/items/0/findings").spliterator(),false)
                    .filter(h->h.path("code").asText().equals("CLA.016")).toList();
            assertEquals(c.get("code").asText().equals("CLA.016")?1:0,hits.size(),sql);
            if(!hits.isEmpty()){
                boolean write=sql.contains("SET id=");
                assertEquals(write?"PRIMARY_KEY_ASSIGNMENT":"PRIMARY_KEY_READ_IN_SET",hits.getFirst().path("reasonCode").asText());
                assertEquals("CURRENT_PERSISTENT_TABLE",hits.getFirst().path("basis").asText());
                assertFalse(hits.getFirst().path("executed").asBoolean(true));
            }
            if(!hits.isEmpty() && !sql.contains("SET id=")){
                assertEquals("primary_key_read_in_set",hits.getFirst().at("/locations/0/metric").asText());
                assertTrue(hits.getFirst().path("advice").asText().contains("读取"));
            }
            assertFalse(sent.stream().anyMatch(s->s.startsWith("UPDATE") || s.startsWith("EXPLAIN")),sql);
        }
    }
    @Test void fixedComparisonCanUseOnlyTheDictionaryWithoutAskingForIndexAdvice()throws Exception{
        String sql="SELECT id FROM t WHERE id <=> '8765421'";var sent=new ArrayList<String>();
        var r=run("analyze",new Fake(),sql,true,sent,null,"--soar-rule-policy");
        assertEquals(0,r.exit(),r.err());var item=r.report().at("/items/0");
        assertEquals("METADATA_ONLY",item.at("/verification/reasonCode").asText());
        assertTrue(item.path("findings").findValuesAsText("code").contains("ARG.003"));
        assertTrue(item.path("findings").findValuesAsText("value").contains("string"));
        assertFalse(item.has("catalogIndexAdvice"));assertFalse(item.toString().contains("8765421"));
        assertFalse(sent.stream().anyMatch(s->s.startsWith("EXPLAIN") || s.contains("8765421")));
        var temp=new Fake();temp.tableDefinition="CREATE TEMPORARY TABLE t(id INT)";
        item=run("analyze",temp,sql,true,new ArrayList<>(),null,"--soar-rule-policy").report().at("/items/0");
        assertEquals("PARTIAL",item.at("/diagnosis/status").asText());
        assertFalse(item.path("findings").findValuesAsText("code").contains("ARG.003"));
        for(String bad:List.of(sql.replace("FROM t","FROM other.t"),sql.replace("'8765421'","?"),sql+" FOR UPDATE")){
            sent.clear();run("analyze",new Fake(),bad,true,sent,null,"--soar-rule-policy");assertTrue(sent.isEmpty(),bad);
        }
        sent.clear();run("compare",new Fake(),sql,true,sent,null,"--soar-rule-policy");assertTrue(sent.isEmpty());
    }
    @Test void indexOnlyReviewReportsNullSafeConversionWithoutExplainingOrExposingLiteral()throws Exception{
        var sent=new ArrayList<String>();String sql="SELECT id FROM t WHERE id <=> '7654321'";
        var r=run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice","--soar-rule-policy");
        assertEquals(0,r.exit(),r.err());var item=r.report().at("/items/0");
        assertEquals("INDEX_METADATA_ONLY",item.at("/verification/reasonCode").asText());
        assertTrue(java.util.stream.StreamSupport.stream(item.path("findings").spliterator(),false)
                .anyMatch(f->f.path("code").asText().equals("ARG.003") && f.path("locations").size()>=2));
        assertFalse(item.toString().contains("7654321"));
        assertFalse(sent.stream().anyMatch(s->s.startsWith("EXPLAIN") || s.contains("7654321")));
    }
    @Test void groupedNullSafeEqualityReportsBoundKeyWithoutSendingTheSample()throws Exception{
        var sent=new ArrayList<String>();String sql="SELECT id FROM t WHERE id <=> 314 GROUP BY id";
        var r=run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice");
        var item=r.report().at("/items/0");assertEquals(0,r.exit(),r.err());
        assertEquals("INDEX_METADATA_ONLY",item.at("/verification/reasonCode").asText());
        assertTrue(java.util.stream.StreamSupport.stream(item.path("findings").spliterator(),false)
                .anyMatch(f->f.path("code").asText().equals("GRP.001") && f.path("locations").size()==2));
        assertFalse(sent.stream().anyMatch(s->s.startsWith("EXPLAIN") || s.contains("314")));
    }
    @Test void writeIndexReviewOnlyReadsBoundMetadataAndRejectsQualifiedOrUnboundBeforeJdbc()throws Exception{
        var sent=new ArrayList<String>();String sql="DELETE FROM t WHERE id=314";
        var r=run("analyze",new Fake(),sql,true,sent,null,"--soar-index-advice");
        assertEquals(0,r.exit(),r.err());var item=r.report().at("/items/0");
        assertEquals("METADATA_ONLY",item.at("/verification/reasonCode").asText());
        assertTrue(item.at("/catalogIndexAdvice/tables/0/combinedDdlPreview").asText().contains("ADD INDEX `idx_id_2`"));assertTrue(sent.stream().anyMatch(s->s.contains("SHOW CREATE TABLE")));
        assertFalse(sent.stream().anyMatch(s->s.startsWith("EXPLAIN")||s.equals(sql)));
        for(String bad:List.of("DELETE FROM src.t WHERE id=314","UPDATE t SET x=? WHERE id=314",
                "INSERT INTO src.dest(x) SELECT x FROM t","DELETE FROM t;DELETE FROM t")){
            sent.clear();var no=run("analyze",new Fake(),bad,true,sent,null,"--soar-index-advice");
            assertTrue(sent.isEmpty(),bad);assertFalse(no.report().at("/items/0").has("catalogIndexAdvice"));
        }
    }
    @Test void configuredSamplingRequiresExplicitOptInAndNeverWidensIt()throws Exception{
        String sql="SELECT id FROM t WHERE id=1";
        var config=dir.resolve("policy.json");
        var sent=new ArrayList<String>();
        Files.writeString(config,"{\"min-cardinality\":50.5,\"max-total-rows\":0}");
        var blocked=run("analyze",new Fake(),sql,true,sent,null,"--soar-config",config.toString());
        assertEquals(2,blocked.exit());assertTrue(sent.isEmpty());
        assertTrue(blocked.err().contains("采样"),blocked::err);
        for(var args:List.of(List.of("--soar-index-sample-rows","2","--soar-index-min-percent","50"),
                List.of("--soar-index-sample-rows","4097"))){
            var flags=new ArrayList<>(List.of("--soar-config",config.toString()));flags.addAll(args);
            assertEquals(2,run("analyze",new Fake(),sql,true,sent,null,flags.toArray(String[]::new)).exit());
            assertTrue(sent.isEmpty());
        }
        var authorized=new Fake();authorized.expectedSql=sql;
        var result=run("analyze",authorized,sql,true,sent,null,"--soar-index-sample-rows","4","--soar-rule-policy","--soar-config",config.toString());
        assertEquals(0,result.exit(),result::err);
        var sample=result.report().at("/items/0/indexSample");
        assertEquals("ROW_BUDGET_DISABLED",sample.path("reasonCode").asText());
        assertEquals(0,sample.path("aggregateRequests").asInt(-1));
        assertEquals(50.5,sample.path("minDistinctPercent").asDouble());
        assertFalse(sent.stream().anyMatch(q->q.contains("START TRANSACTION")||q.contains("MAX_EXECUTION_TIME")));
    }
    @Test void fixedOversizeFallbackRequiresAProveablePositiveCap()throws Exception{
        var config=dir.resolve("sampling.json");
        for(String policy:List.of("{}","{\"max-total-rows\":0}","{\"max-total-rows\":5}","{\"max-total-rows\":18446744073709551615}")){
            Files.writeString(config,policy);
            var sent=new ArrayList<String>();
            var result=run("analyze",new Fake(),"SELECT id FROM t",true,sent,null,"--soar-index-sample-rows","4",
                    "--soar-index-fixed-over-budget","--soar-config",config.toString());
            assertEquals(2,result.exit());assertTrue(sent.isEmpty());assertTrue(result.err().contains("max-total-rows"));
        }
    }
    @Test void countOnOuterSideExplainsRefusalWithoutOpeningJdbc()throws Exception{
        var sql="SELECT COUNT(r.id) n FROM t l LEFT JOIN u r ON l.id=r.id AND r.id IS NOT NULL";
        var sent=new ArrayList<String>();
        var row=run("analyze",new Fake(),sql,true,sent,null,"--soar-rewrite","countstar").report.at("/items/0");
        assertEquals("RULE_PRECONDITION_NOT_MET",row.at("/rewriteSteps/0/reasonCode").asText());
        assertTrue(row.at("/rewriteSteps/0/explanation").asText().contains("外连接"));
        assertTrue(row.path("candidates").isEmpty());
        for(String bad:List.of(sql.replace("JOIN u","JOIN other.u"),sql+" AND l.id=?",sql+" FOR UPDATE")){
            var rejected=run("analyze",new Fake(),bad,true,sent,null,"--soar-rewrite","countstar").report.at("/items/0");
            assertTrue(rejected.path("candidates").isEmpty());
        }
        var missing=run("analyze",new Fake(),sql,false,sent,null,"--soar-rewrite","countstar").report.at("/items/0");
        assertFalse(missing.has("rewriteSteps"));assertEquals("SAMPLE_NOT_CONFIRMED",missing.at("/rewrite/reasonCode").asText());
        assertTrue(sent.isEmpty(),sent::toString);
    }
    @Test void selectProjectionChainUsesCatalogOnceAndKeepsDistinctWhenUnproved()throws Exception{
        String q="SELECT DISTINCT x.* FROM t x WHERE x.id=4719";
        starColumns=List.of("id","v");
        for(boolean key:List.of(true,false)){
            var sent=new ArrayList<String>();var file=dir.resolve("distinct-"+key+".json");
            var f=new Fake();f.tableDefinition="CREATE TABLE t(id INT NOT NULL,v INT"+(key?",PRIMARY KEY(id)":"")+") ENGINE=InnoDB";
            var result=run("analyze",f,q,true,sent,file,"--soar-rewrite","distinctstar,star2columns");
            var row=result.report.at("/items/0");assertEquals(0,result.exit(),result::err);
            assertEquals("REWRITE_METADATA_ONLY",row.at("/verification/reasonCode").asText());
            var steps=row.path("rewriteSteps");
            assertEquals(List.of("star2columns","distinctstar"),steps.findValuesAsText("rule"));
            assertEquals("/rewriteVersions/0",steps.at("/1/inputSource").asText());
            assertEquals(key?"CANDIDATE_GENERATED":"RULE_PRECONDITION_NOT_MET",steps.at("/1/reasonCode").asText());
            if(!key)assertTrue(steps.at("/1/explanation").asText().contains("唯一键"));
            assertFalse(row.has("_private")||row.has("measurement")||row.toString().contains("4719"));
            var versions=JSON.readTree(file.toFile()).at("/items/0/_private/rewriteVersions");
            String first=q.replace("x.*","`x`.`id`, `x`.`v`");
            assertEquals(key?2:1,versions.size());assertEquals(first,versions.get(0).asText());
            if(key)assertEquals(first.replace("DISTINCT",""),versions.get(1).asText());
            assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT * FROM `t` LIMIT 0"),sent.subList(5,sent.size()));
        }
    }
    @Test void projectionChainCannotBypassAttestationOrUnsafeShapeChecks()throws Exception{
        String sql="SELECT x.*, COUNT(y.id) AS n FROM t x JOIN u y ON x.id=y.id GROUP BY x.id";
        var sent=new ArrayList<String>();
        for(String bad:List.of(sql.replace("JOIN u","JOIN other.u"),sql.replace("y.id)","other.u.id)"),
                sql.replace("y.id)","unknown.id)"),sql.replace("y.id)","id)"),sql.replace("y.id)","?)"),
                sql+" FOR UPDATE",sql+"; SELECT 2",sql.replace("COUNT","unsafe_fn"))){
            run("analyze",new Fake(),bad,true,sent,null,"--soar-rewrite","countstar,star2columns");
            assertTrue(sent.isEmpty(),()->bad+" "+sent);
        }
        run("analyze",new Fake(),sql,false,sent,null,"--soar-rewrite","countstar,star2columns");
        run("compare",new Fake(),sql,true,sent,null,"--soar-rewrite","countstar,star2columns");
        assertTrue(sent.isEmpty(),sent::toString);
    }
    @Test void indexSummaryOnlyAggregatesExistingPhysicalRequests()throws Exception{
        for(String sql:List.of("SELECT id FROM t WHERE id=314","SELECT * FROM t WHERE id=314 UNION ALL SELECT * FROM t WHERE id=315")){
            var base=new Fake();base.expectedSql=sql;
            var extra=new Fake();extra.expectedSql=sql;
            var before=new ArrayList<String>();var after=new ArrayList<String>();
            var one=run("analyze",base,sql,true,before,null,"--soar-index-advice");
            var two=run("analyze",extra,sql,true,after,null,"--soar-index-advice","--index-summary");
            assertEquals(0,two.exit(),two.err());
            assertEquals(before,after);
            assertEquals(base.queries,extra.queries);
            assertEquals(one.report().get("items"),two.report().get("items"));
            assertFalse(one.report().has("indexSummary"));
            var group=two.report().at("/indexSummary/groups/0");
            assertEquals("K1",group.path("id").asText(),two.report()::toString);
            assertEquals("NEEDS_TEST",group.path("status").asText());
            assertEquals(1,group.path("calls").asInt());
            var ref=group.at("/sources/0/evidenceRef").asText();
            assertEquals("ADD_INDEX",two.report().at(ref).path("type").asText());
            assertFalse(group.toString().contains("314") || group.toString().contains("idx_"));
            assertFalse(after.stream().anyMatch(q->q.startsWith("ALTER ")||q.startsWith("CREATE ")||q.equals(sql)));
        }
    }
    @Test void indexSummaryCannotOpenNewPaths()throws Exception{
        String sql="SELECT id FROM t WHERE id=314";
        var sent=new ArrayList<String>();
        assertEquals(2,run("analyze",new Fake(),sql,true,sent,null,"--index-summary").exit());
        for(String mode:List.of("offline","compare"))
            assertEquals(2,run(mode,new Fake(),sql,true,sent,null,"--index-summary","--soar-index-advice").exit());
        assertEquals(2,run("analyze",new Fake(),sql,true,sent,null,"--index-summary","--soar-index-advice","--soar-index-sample-rows","2").exit());
        var excluded=run("analyze",new Fake(),sql,false,sent,null,"--index-summary","--soar-index-advice");
        assertEquals("SAMPLE_NOT_CONFIRMED",excluded.report().at("/indexSummary/gaps/0/reasonCode").asText());
        assertTrue(sent.isEmpty());
        var f=new Fake();f.expectedSql=sql;f.tableDefinition="CREATE TEMPORARY TABLE t(id INT)";
        var report=run("analyze",f,sql,true,sent,null,"--index-summary","--soar-index-advice").report();
        assertEquals(0,report.at("/indexSummary/needsTestCoverage/templates").asInt(-1));
    }
}
