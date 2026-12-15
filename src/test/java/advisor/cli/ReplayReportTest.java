package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.cli.WorkloadOnline.JSON;

class ReplayReportTest {
    ObjectNode trial(double before,double after,int slower,long rows,int count)throws Exception{
        var item=JSON.createObjectNode();
        var opt=item.putObject("optimization");
        opt.putObject("baseline").put("private","sentinel");
        opt.putArray("candidates").addObject().put("id","C1").put("admitted",true)
                .putArray("edits").addObject().put("rule","DATE").put("blockId",1).put("extra","sentinel");
        var n=new int[2];
        var trials=AutomaticTrials.run(1,i->new GroupedYearComparison.Result(
                new GroupedYearComparison.Rows(Map.of(),List.of(),count),
                new GroupedYearComparison.Run(i==0?1L:rows,i==0?before:++n[i]<=slower+1?after:Math.min(before,after),null)));
        AutomaticReport.measured(item,trials,true);
        return item;
    }
    String decision(ObjectNode a,ObjectNode b){
        var g=JSON.createObjectNode().put("reasonCode","COMPLETED");
        g.putArray("samples").add(a).add(b);
        AutomaticReport.replayDecision(g);
        assertFalse(g.has("winner"));
        return g.path("status").asText();
    }
    @Test void compareRawReadingsAndGiveMismatchPrecedence()throws Exception{
        var gain=trial(10,5,0,1,1);
        var regression=trial(10,11,6,1,1);
        assertEquals("ALL_SAMPLED_GAIN",decision(gain,gain));
        assertEquals("REGRESSION",decision(gain,regression));
        assertEquals("REGRESSION",decision(JSON.createObjectNode(),regression));
        for(var other:List.of(trial(10,11,5,1,1),trial(20,21.8,8,1,1),trial(5,5.9,8,1,1),
                trial(.201,.203,8,1,1),trial(10,5,0,2,1),trial(10,5,0,1,0)))
            assertEquals("NO_UNIFORM_GAIN",decision(gain,other));
        var partial=JSON.createObjectNode();
        assertEquals("INCONCLUSIVE",decision(gain,partial));
        partial.putObject("verification").put("reasonCode","RESULT_MISMATCH");
        assertEquals("RESULT_MISMATCH",decision(regression,partial));
    }
    @Test void publicFindingsExplainSkipsWithoutCopyingFreeText(){
        for(String code:List.of("ALREADY_COVERED","GROUP_FILTER_CONFLICT","GROUP_FILTER_REDUNDANT","COUNTERS_PERMISSION_DENIED")){
            var item=JSON.createObjectNode();
            item.putObject("verification").put("reasonCode",code).put("explanation","sentinel");
            var view=AutomaticReport.publicSample(item);
            assertFalse(view.toString().contains("sentinel"));
            assertFalse(view.at("/verification/explanation").asText().contains("原因码"),code);
        }
    }
    @Test void noNestedSecrets()throws Exception{
        var gain=trial(10,5,0,1,1);
        gain.putObject("_private").put("sourceSql","sentinel");
        gain.withObjectProperty("optimization").putObject("unknown").put("status","sentinel");
        var view=AutomaticReport.publicSample(gain);
        assertFalse(view.toString().contains("sentinel"));
        assertEquals(8,view.at("/optimization/candidates/0/rounds").size());
    }
}
