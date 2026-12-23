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
        AutomaticShape.Kind.orKeys,"select id from t where a=1 or b=2 or a=3",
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
    @Test void planNotesUseOnlyPairedEvidenceAndSurvivePublicRendering(){
        var json=new ObjectMapper();
        for(String mode:List.of("first","new","both","same","different","unpaired")){
            var item=json.createObjectNode();
            var opt=item.putObject("optimization");
            var before=opt.putObject("baseline").putArray("accessPlan");
            var c=opt.putArray("candidates").addObject().put("id","C1");
            c.putArray("edits").addObject().put("rule","POSITIVE_IN_SEMIJOIN");
            var a=before.addObject().put("queryBlock",1).put("access","ref").put("indexRole","SELECTED").put("index","hidden");
            var b=c.putArray("accessPlan").addObject();
            b.setAll(a);
            if(mode.equals("different"))b.put("index","other");
            if(mode.equals("both"))a.put("materialized",true);
            if(mode.equals("new") || mode.equals("both"))b.put("materialized",true);
            if(mode.equals("first"))a.put("firstMatch",true);
            boolean paired=mode.equals("same") || mode.equals("different");
            AutomaticReport.explainAccess(before,c,paired?PlanComparison.Mode.FIELD_COMPARISON:PlanComparison.Mode.SIDE_BY_SIDE);
            c.withArray("planNotes").add("hidden");
            var view=AutomaticReport.publicSample(item);
            var text=new StringWriter();
            AutomaticReport.print(view,new PrintWriter(text,true),false);
            for(String result:List.of(view.toString(),text.toString())){
                assertFalse(result.contains("hidden"));assertTrue(result.contains("sub2join"));
                assertEquals(mode.equals("first"),result.contains("FIRST_MATCH"));
                assertEquals(mode.equals("new"),result.contains("MATERIALIZATION"));
                assertEquals(mode.equals("same"),result.contains("SAME_ACCESS"));
                assertEquals(!paired,result.contains("UNPAIRED"));
            }
        }
    }
    @Test void expandedDeadlineCapsEachExecutionAndNeverSetsZero()throws Exception{
        var timeouts=new ArrayList<Integer>();
        var s=WorkloadCompareTest.proxy(java.sql.Statement.class,(o,m,a)->switch(m.getName()){
            case "setQueryTimeout"->{timeouts.add((Integer)a[0]);yield null;}
            case "execute"->false;
            default->throw new AssertionError(m);
        });
        var c=WorkloadCompareTest.proxy(java.sql.Connection.class,(o,m,a)->m.getName().equals("createStatement")?s:null);
        for(long ms:List.of(10000L,2900L,800L)){
            var end=System.nanoTime()+ms*1000000;
            WorkloadDeadline.Action<Boolean> run=conn->conn.createStatement().execute("SELECT 1");
            if(ms<1000)assertThrows(java.sql.SQLTimeoutException.class,()->WorkloadDeadline.run(end,()->c,run,null,true));
            else WorkloadDeadline.run(end,()->c,run,null,true);
        }
        assertEquals(List.of(5,2),timeouts);
    }
    @Test void sharedPrefixAndStaleEventCannotSupplyCounters()throws Exception{
        String prefix="SELECT "+" ".repeat(1200),sql=prefix+"1";
        for(String observed:List.of(prefix,prefix+"2",sql)){
            var event=WorkloadCompareTest.row(observed,1L,100L,observed.equals(sql)?10L:11L);
            var result=GroupedYearComparison.run(WorkloadCompareTest.stmt(sql,event,null),sql);
            assertEquals("UNATTRIBUTED_COUNTERS",result.run().reasonCode());
            assertNull(result.run().serverMs());
        }
    }
}
