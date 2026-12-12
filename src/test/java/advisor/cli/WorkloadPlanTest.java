package advisor.cli;

import static org.junit.jupiter.api.Assertions.*;
import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;

class WorkloadPlanTest {
    @Test void jsonScreenUsesOriginalNodePathsAndNeverInfersSelectType(){
        String json="""
                {"query_block":{"nested_loop":[
                  {"table":{"table_name":"SECRET_A","access_type":"ALL","rows_examined_per_scan":9,"filtered":"100.0"}},
                  {"table":{"table_name":"SECRET_B","access_type":"ALL","rows_examined_per_scan":10,"filtered":"50.0"}},
                  {"table":{"table_name":"SECRET_C","access_type":"ref","ref":["SECRET_A.id"],"rows_examined_per_scan":11,"filtered":"49.0"}}
                ]}}
                """;
        var base=new ObjectMapper().createObjectNode();base.putArray("findings");
        var analysis=new MysqlAdvisor.PlannedAnalysis(new AnalysisReport(List.of(),List.of(),List.of(),List.of()),json);
        var options=new TraditionalPlan.Options(Set.of("SIMPLE"),Set.of("ALL"),10,50);
        var item=WorkloadOnline.diagnosis(base,analysis,false,options);
        var screen=item.required("jsonPlanScreen");
        assertEquals("JSON",screen.required("format").asText());
        assertEquals("SELECT_TYPE_UNAVAILABLE",screen.required("selectTypeReason").asText());
        assertFalse(item.toString().contains("SECRET"));
        assertEquals(List.of("ACCESS_TYPE","ACCESS_TYPE","NO_REF","ESTIMATED_ROWS","HIGH_FILTERED","ESTIMATED_ROWS"),
                screen.required("findings").findValuesAsText("code"));
        int[] rows={0,1,1,1,1,2};
        for(int i=0;i<rows.length;i++){
            var loc=screen.at("/findings/"+i+"/locations/0");
            assertEquals("originalPlan",loc.required("source").asText());
            assertEquals(item.at("/originalPlan/"+rows[i]+"/path").asText(),loc.required("path").asText());
        }
        assertEquals("rows/scan",screen.at("/findings/3/locations/0/unit").asText());
        assertEquals(50,screen.at("/findings/4/locations/0/value").asInt());
        assertFalse(WorkloadOnline.diagnosis(base,analysis,false).has("jsonPlanScreen"));
        var off=WorkloadOnline.diagnosis(base,analysis,true,new TraditionalPlan.Options(Set.of(),Set.of(),0,0));
        assertEquals(List.of("NO_REF"),off.at("/jsonPlanScreen/findings").findValuesAsText("code"));
        assertEquals("SECRET_A",off.at("/_private/originalPlan/query_block/nested_loop/0/table/table_name").asText());
    }

    @Test void neverPrintRawCellsOrServerWarningTextButKeepNumericEvidence(){
        var sdk=new MysqlAdvisor();
        var base=sdk.inspectTraditionalPlan("select_type\ttable\ttype\trows\tref\tfiltered\tExtra\nSIMPLE\tt\tALL\t10000\tNULL\t100\tSECRET_EXTRA");
        var plan=new TraditionalPlan(base.rows(),base.findings(),base.explanations(),new TraditionalPlan.Session(
            List.of(new TraditionalPlan.Warning("Note",1003,"SECRET_SQL")),42d,List.of()));
        var node=new ObjectMapper().createObjectNode();WorkloadPlan.attach(node,plan,true);
        var pub=node.path("traditionalPlan");assertFalse(pub.toString().contains("SECRET"));
        assertEquals("EXP.000",pub.path("upstreamCode").textValue());assertEquals(1003,pub.at("/session/warnings/0/code").asInt());
        assertEquals("cost units",pub.at("/session/lastQueryCostUnit").asText());
        assertEquals(42d,pub.at("/session/lastQueryCost").asDouble());assertTrue(pub.path("findings").toString().contains("10000"));
        assertTrue(pub.path("findings").toString().contains("rows[0]"));
        assertTrue(node.at("/_private/traditionalPlan").toString().contains("SECRET_SQL"));
    }
}
