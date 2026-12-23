package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AutomaticShapesCliTest {
    @TempDir Path dir;
    private static final Map<AutomaticShape.Kind,String> CASES=Map.of(
        AutomaticShape.Kind.joinKeys,"select x.id from t x join u y on x.id=y.id where x.id=1 or x.id=2",
        AutomaticShape.Kind.semiKeys,"select id from t where id in (select id from u where id=1)",
        AutomaticShape.Kind.groupFilter,"select state,count(*) from t group by state having state in ('AA','BB') order by state");
    @Test void noImplicitAuthorizationOrFanout()throws Exception{
        var cli=new WorkloadOnlineCliTest();cli.dir=dir;
        var calls=new ArrayList<String>();
        for(var e:CASES.entrySet()){
            var name=e.getKey().name();
            var q=e.getValue();
            var prepared=new MysqlAdvisor().prepareAutomatic(q,AnalyzeOptions.DEFAULT,e.getKey());
            assertThrows(IllegalArgumentException.class,()->prepared.explainGenerated(null,q));
            for(var pair:List.of(List.of("--top","11"),List.of("--replay-file","missing"))){
                var r=cli.run("compare",null,q,true,calls,null,"--auto-optimize","--auto-shape",name,pair.getFirst(),pair.getLast());
                assertEquals(2,r.exit());
            }
            var denied=cli.run("compare",null,q,false,calls,null,"--auto-optimize","--auto-shape",name);
            assertEquals("SAMPLE_NOT_CONFIRMED",denied.report().at("/items/0/optimization/decision/reasonCode").asText());
            for(String sql:List.of(q+" FOR UPDATE",q+";DELETE FROM t",q.replace("from t","from db.t"),q+" ".repeat(10001)+"LIMIT 1")){
                var batch=cli.run("compare",null,sql,true,calls,null,"--auto-optimize","--auto-shape",name);
                assertEquals(0,batch.exit(),batch.err());
                var input=Files.writeString(dir.resolve("input.sql"),sql);
                var out=new StringWriter();
                int rc=Main.run(new String[]{"compare","--sql-file",input.toString(),"--url","jdbc:mysql://localhost/clone",
                        "--user","reader","--password-stdin","--isolated-readonly","--auto-optimize","--auto-shape",name,"--format","json"},
                        new StringReader("x\n"),new PrintWriter(out,true),new PrintWriter(new StringWriter()),
                        (u,n,p)->{throw new AssertionError("unexpected connection");});
                assertEquals(1,rc);
                assertFalse(out.toString().contains("from t"));
            }
            assertTrue(calls.isEmpty());
        }
    }
    @Test void evidenceFollowsParsedBlockNotCandidateKeysOrNames()throws Exception{
        var json=new ObjectMapper();
        var doc=json.readTree("""
            {"query_block":{"select_id":9,"nested_loop":[
             {"table":{"table_name":"secret","access_type":"ALL","possible_keys":["secret"],"rows_examined_per_scan":42}},
             {"table":{"table_name":"secret","access_type":"ref","key":"secret","materialized_from_subquery":{
              "query_block":{"select_id":2,"table":{"table_name":"secret","access_type":"range"}}}}}]}}
            """);
        var raw=json.createObjectNode();
        var plan=WorkloadOnline.accesses(doc.toString());
        AutomaticReport.annotate(plan,doc);
        ((com.fasterxml.jackson.databind.node.ObjectNode)plan.get(2)).withObjectProperty("estimatedRowsPerScan").put("secret",42);
        raw.set("originalPlan",plan);
        var safe=AutomaticReport.publicSample(raw).path("originalPlan");
        assertFalse(safe.toString().contains("secret"));
        assertEquals("NONE",safe.get(0).path("indexRole").asText());
        assertEquals(42,safe.get(0).path("estimatedRowsPerScan").asInt());
        assertEquals(9,safe.get(1).path("queryBlock").asInt());
        assertEquals("SELECTED",safe.get(1).path("indexRole").asText());
        assertEquals(2,safe.get(2).path("queryBlock").asInt());
        assertTrue(safe.get(2).path("materialized").asBoolean());
        assertEquals("UNKNOWN",safe.get(2).path("indexRole").asText());
    }
}
