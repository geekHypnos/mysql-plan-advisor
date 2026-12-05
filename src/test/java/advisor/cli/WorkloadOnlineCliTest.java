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
    String actualDatabase="clone",grants="GRANT SELECT ON fixture.* TO reader@%";
    static final ObjectMapper JSON=new ObjectMapper();
    record Result(int exit,JsonNode report,String err){}
    Result run(String mode,Fake f,String sql,boolean attest,List<String> submitted,Path privatePath)throws Exception{
        var d=JSON.createObjectNode();var c=d.putArray("classes").addObject().put("attribute","fingerprint").put("checksum","AB")
            .put("query_count",1).put("fingerprint","select ?");
        c.putObject("metrics").putObject("Query_time").put("sum","1");c.putObject("example").put("query",sql).put("as_select","SENTINEL");
        c.putArray("tables").addObject().put("create","SENTINEL").put("status","SENTINEL");
        var pf=new WorkloadTarget("jdbc:mysql://localhost/clone","reader","source",Map.of("AB",
            new WorkloadTarget.Attestation("source",WorkloadTarget.sha(attest?sql:"different"))));
        var input=dir.resolve("digest.json");var profile=dir.resolve("profile.json");JSON.writeValue(input.toFile(),d);JSON.writeValue(profile.toFile(),pf);
        List<String> args=new ArrayList<>(List.of("workload","--digest",input.toString(),"--target-profile",profile.toString(),
            "--mode",mode,"--format","json","--password-stdin","--isolated-readonly"));
        if(privatePath!=null)args.addAll(List.of("--include-sql","--private-report",privatePath.toString()));
        var out=new StringWriter();var err=new StringWriter();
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
}
