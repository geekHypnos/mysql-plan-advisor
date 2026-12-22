package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.cli.WorkloadOnline.JSON;

class IndexMatrixTest {
    static ObjectNode trial(double... times){
        var t=JSON.createObjectNode();
        for(int i=0;i<times.length;i++){
            var c=t.putObject("ABCD".substring(i,i+1)).put("resultRows",1).put("selectedNewKey",i>=2);
            var a=c.putArray("rounds");
            for(int j=0;j<8;j++)a.addObject().put("serverMs",times[i]).put("rowsExamined",20);
        }
        return t;
    }
    static ObjectNode compare(ObjectNode t,ObjectNode reverse){return IndexMatrix.evaluate("ABCD",List.of(t,reverse),true);}
    static void check(String verdict,double... times){
        var t=trial(times);
        var result=compare(t,t);
        assertEquals(verdict,result.path("readVerdict").asText(),result::toString);
        assertFalse(result.at("/edges/AC/runs/0").has("wins"));
        assertTrue(IndexMatrix.text(result).contains(verdict));
    }
    @Test void marginalNotNet(){
        check("REWRITE_ONLY",100,10,95,11);
        check("REWRITE_ONLY",100,20,95,21);
        check("INDEX_ONLY",100,98,8,9);
        check("COMBINED_GAIN",100,95,90,5);
        check("INCONCLUSIVE",100,20,25,21);
        check("REGRESSION",100,120,105,115);
        check("NO_CLEAR_GAIN",100,99,98,97);
        check("REWRITE_ONLY",10,9,10,9);
        check("NO_CLEAR_GAIN",9,8.05,9,8.05);
        check("NO_CLEAR_GAIN",11,10,11,10);
    }
    @Test void incompleteOrContradictory(){
        var t=trial(100,20,90,5);
        assertEquals("RESULT_MISMATCH",IndexMatrix.evaluate("ABCD",List.of(t,t),false).path("readVerdict").asText());
        assertEquals("INCONCLUSIVE",compare(t,trial(100,130,90,5)).path("readVerdict").asText());
        for(String reason:List.of("INCOMPLETE_COUNTERS","TIMEOUT","RESULT_WARNING","RESULT_BUDGET_EXCEEDED","UNATTRIBUTED_EVENT")){
            var bad=t.deepCopy();
            ((ObjectNode)bad.at("/D/rounds/1")).put("reasonCode",reason);
            var verdict=compare(t,bad);
            assertEquals("INCONCLUSIVE",verdict.path("readVerdict").asText());
            assertEquals("OBSERVED_READ_GAIN",verdict.at("/edges/AB/status").asText());
            assertTrue(verdict.toString().contains(reason));
        }
        ((com.fasterxml.jackson.databind.node.ArrayNode)t.at("/B/rounds")).remove(0);
        assertEquals("INCONCLUSIVE",compare(t,t).path("readVerdict").asText());
        t.remove("B");
        assertEquals("INCONCLUSIVE",compare(t,t).path("readVerdict").asText());
    }
    @Test void twoCellsRequireSelectionAndNoMoreRows(){
        var t=trial(100,100,20);
        t.remove("B");
        for(String status:List.of("INDEX_ONLY","NO_CLEAR_GAIN","INCONCLUSIVE")){
            if(status.equals("NO_CLEAR_GAIN"))((ObjectNode)t.get("C")).put("selectedNewKey",false);
            if(status.equals("INCONCLUSIVE"))((ObjectNode)t.get("C")).put("resultRows",0);
            assertEquals(status,IndexMatrix.evaluate("AC",List.of(t,t),true).path("readVerdict").asText());
        }
        var rows=trial(100,99,20,21);
        rows.at("/C/rounds").forEach(r->((ObjectNode)r).put("rowsExamined",21));
        assertEquals("NO_CLEAR_GAIN",compare(rows,rows).at("/edges/AC/status").asText());
        assertEquals("EXISTING_PREFIX_COVERS",IndexMatrix.evaluate("A",List.of(t,t),true).path("reasonCode").asText());
    }
    @Test void possibleKeysDoNotCountAsSelection(){
        String json="""
            {"query_block":{"select_id":1,"table":{"table_name":"x","access_type":"ALL","possible_keys":["idx_a"]}}}
            """;
        var side=JSON.createObjectNode();
        side.set("plan",WorkloadOnline.accesses(json));
        ExperimentReader.bindPlan(side,json,(alias,key)->"idx_a".equals(key)?"tickets.a":null);
        assertTrue(side.path("selectedNewKey").isBoolean());
        assertFalse(side.path("selectedNewKey").asBoolean());
    }
    @Test void warningThresholdAndFiveWinsAreNotEnough(){
        var t=trial(100,50,100,50);
        for(int i=0;i<3;i++)((ObjectNode)t.at("/B/rounds/"+i)).put("serverMs",101);
        assertEquals("TOO_FEW_PAIRED_WINS",compare(t,t).at("/edges/AB/runs/0/reasonCode").asText());
        ((ObjectNode)t.at("/B/rounds/0")).put("serverMs",50);
        assertEquals("OBSERVED_READ_GAIN",compare(t,t).at("/edges/AB/status").asText());
        ((ObjectNode)t.get("C")).put("selectedNewKey",false);
        t.at("/C/rounds").forEach(r->((ObjectNode)r).put("serverMs",110));
        assertEquals("READ_REGRESSION",compare(t,t).at("/edges/AC/status").asText());
    }
    @Test void shapeIncludesPrecisionAndMultiplicity(){
        var rows=AutomaticTrialsTest.bag(2,"v",java.sql.Types.VARCHAR);
        var other=new GroupedYearComparison.ColumnShape("v",java.sql.Types.VARCHAR,"VARCHAR",8,0,false);
        assertNotEquals(rows,new GroupedYearComparison.Rows(rows.bag(),List.of(other),rows.count()));
        assertNotEquals(rows,AutomaticTrialsTest.bag(1,"v",java.sql.Types.VARCHAR));
    }
    @Test void dualCombinesOnlyIndependentEvidence(){
        var t=trial(100,30,88,2);
        var r=trial(100,31,99,2);
        assertEquals("INCONCLUSIVE",compare(t,r).path("readVerdict").asText());
        var d=DualIndexTrials.decision("ABCD",List.of(t,r));
        assertEquals("COMBINED_GAIN",d.path("readVerdict").asText());
        assertEquals("PARTIAL",d.path("evidenceCompleteness").asText());
        assertEquals(JSON.createArrayNode().add("AC"),d.get("uncertainEdges"));
        assertEquals("ORDER_CONFLICT",d.at("/edges/AC/reasonCode").asText());
        for(String cell:List.of("A","B","C","D")){
            var bad=t.deepCopy();
            ((ObjectNode)bad.at("/"+cell+"/rounds/2")).remove("serverMs");
            var incomplete=DualIndexTrials.decision("ABCD",List.of(t,bad));
            assertEquals("INCONCLUSIVE",incomplete.path("readVerdict").asText());
            for(String edge:List.of("AB","AC","BD","CD","AD"))
                assertEquals(edge.contains(cell),"INCONCLUSIVE".equals(incomplete.at("/edges/"+edge+"/status").asText()));
        }
    }
    @Test void dualAcIsNotAnExclusiveVerdict(){
        var t=trial(100,100,20);
        t.remove("B");
        var d=DualIndexTrials.decision("AC",List.of(t,t));
        assertEquals("INDEX_ON_ORIGINAL",d.path("scope").asText());
        assertEquals("OBSERVED_READ_GAIN",d.path("readVerdict").asText());
        assertEquals("COMPLETE",d.path("evidenceCompleteness").asText());
        assertEquals(1,d.path("edges").size());
    }
}
