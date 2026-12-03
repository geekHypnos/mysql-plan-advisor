package advisor.core;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class RuntimeRulesTest {
    List<Finding> run(String estimate,String actual){
        return RuntimeRules.run(TreePlanParser.parse("-> Parent (actual time=0..200 rows=1 loops=1)\n    -> Child "+estimate+" "+actual),new VerifyOptions(4,100,20));
    }
    @Test void perLoopNotTotal(){assertTrue(run("(cost=1 rows=0.5)","(actual time=0..1 rows=0.5 loops=8)").isEmpty());}
    @Test void divergenceInBothDirectionsAndZero(){
        for(String pair:List.of("1,4","4,1","0,3","3,0")){
            var v=pair.split(",");var f=run("(cost=0 rows="+v[0]+")","(actual time=0..1 rows="+v[1]+" loops=1)");
            assertEquals("ESTIMATE_ACTUAL_DIVERGENCE",f.getFirst().code());
        }
        assertTrue(run("(cost=0 rows=0)","(actual time=0..1 rows=0 loops=1)").isEmpty());
    }
    @Test void missingOrSkippedNeverImpliesDivergence(){
        assertTrue(run("(cost=2 rows=1000)","(never executed)").isEmpty());
        assertTrue(run("","(actual time=0..1 rows=1 loops=1)").isEmpty());
        assertTrue(run("(cost=1 rows=100)","").isEmpty());
    }
    @Test void hotOnlyOnChildByInclusiveTimeOrLoops(){
        var f=run("","(actual time=1..25 rows=1 loops=4)");
        assertEquals(1,f.size());assertEquals("HOT_RUNTIME_ITERATOR",f.getFirst().code());
        assertTrue(f.getFirst().evidence().contains(Evidence.plan("root/0","inclusive_total_ms",100d,"ms")));
        assertEquals(1,run("","(actual time=0..0 rows=1 loops=20)").size());
        assertTrue(run("","(actual time=0..1 rows=1 loops=19)").isEmpty());
    }
}
