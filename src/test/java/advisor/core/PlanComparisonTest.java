package advisor.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlanComparisonTest {
    final MysqlAdvisor sdk = new MysqlAdvisor();
    String plan(String fragment){return "{\"query_block\":{"+fragment+"}}";}
    String table(String fields){return "\"table\":{\"table_name\":\"t\""+fields+"}";}
    String base(){return plan(table(""));}
    @Test void comparesLocalEvidenceNotIdentityOrSpeed(){
        var c=sdk.comparePlans(plan(table(",\"access_type\":\"ALL\",\"cost_info\":{\"x\":1}")),
            plan(table(",\"access_type\":\"range\",\"key\":\"idx\",\"rows_examined_per_scan\":0")));
        assertEquals(PlanComparison.Mode.FIELD_COMPARISON,c.mode());
        var access=c.fields().stream().filter(f->f.metric().equals("access_type")).findFirst().orElseThrow();
        assertEquals("ALL",access.original().orElseThrow().value());
        assertEquals("range",access.candidate().orElseThrow().value());
        var rows=c.fields().stream().filter(f->f.metric().equals("rows_examined_per_scan")).findFirst().orElseThrow();
        assertTrue(rows.original().isEmpty());
        assertEquals(0L,rows.candidate().orElseThrow().value());
        assertEquals("root/table",rows.candidate().get().path());
        assertEquals("rows/scan",rows.candidate().get().unit());
        assertTrue(c.candidate().contains(rows.candidate().get()));
        assertTrue(c.reason().contains("不验证"));
    }
    @Test void wrapperFlagsAndUnchangedOrIncreasedRows(){
        for(int n:new int[]{1,2}){
            String prefix="\"ordering_operation\":{";
            var c=sdk.comparePlans(plan(prefix+table(",\"rows_examined_per_scan\":1")+"}"),
                plan(prefix+"\"using_filesort\":false,"+table(",\"rows_examined_per_scan\":"+n)+"}"));
            var rows=c.fields().stream().filter(x->x.metric().equals("rows_examined_per_scan")).findFirst().orElseThrow();
            assertEquals(Evidence.plan("root/ordering_operation/table","rows_examined_per_scan",1L,"rows/scan"),rows.original().orElseThrow());
            assertEquals(Evidence.plan("root/ordering_operation/table","rows_examined_per_scan",(long)n,"rows/scan"),rows.candidate().orElseThrow());
            var f=c.fields().stream().filter(x->x.metric().equals("using_filesort") && x.candidate().isPresent()).findFirst().orElseThrow();
            assertEquals("root/ordering_operation",f.candidate().get().path());
            assertEquals(false,f.candidate().get().value());
            assertTrue(f.original().isEmpty());
        }
    }
    @Test void unsupportedShapesAreNotMatched(){
        String loop="\"nested_loop\":[{"+table("")+"},{"+table("")+"}]";
        String left="{"+table("")+"}",right=left.replace("\"t\"","\"s\"");
        var join=sdk.comparePlans(plan("\"nested_loop\":["+left+","+right+"]"),
                plan("\"nested_loop\":["+right+","+left+"]"));
        assertEquals(PlanComparison.Mode.SIDE_BY_SIDE,join.mode());
        for(String p:new String[]{plan(loop),plan("\"ordering_operation\":{"+table("")+"}"),
                plan(table("").replace("\"t\"","\"other\"")),plan("\"message\":\"no tables\"")})
            assertEquals(PlanComparison.Mode.SIDE_BY_SIDE,sdk.comparePlans(base(),p).mode());
        String msg=plan("\"message\":\"no tables\"");
        assertFalse(sdk.comparePlans(msg,msg).original().isEmpty());
    }
    @Test void sideBySideRetainsPerScanUnitsButDoesNotClaimComparableRows(){
        var c=sdk.comparePlans(plan(table(",\"rows_examined_per_scan\":9")),plan("\"message\":\"no tables\""));
        assertEquals(PlanComparison.Mode.SIDE_BY_SIDE,c.mode());assertTrue(c.fields().isEmpty());
        assertTrue(c.original().contains(Evidence.plan("root/table","rows_examined_per_scan",9L,"rows/scan")));
        assertTrue(c.candidate().stream().noneMatch(e->e.metric().equals("rows_examined_per_scan")));
    }
    @Test void unknownBranchNeverVanishes(){
        for(String fragment:new String[]{table("")+",\"future_op\":{}", "\"future_op\":{}"}){
            var c=sdk.comparePlans(base(),plan(fragment));
            assertEquals(PlanComparison.Mode.SIDE_BY_SIDE,c.mode());
            assertTrue(c.reason().contains("root/future_op"));
        }
        assertThrows(IllegalArgumentException.class,()->sdk.parseExplain(plan("\"future_op\":{}")));
    }
    @Test void malformedInputsNameTheSide(){
        for(String bad:new String[]{"{","{}","{\"query_block\":null}",plan("\"table\":42")}){
            assertTrue(assertThrows(IllegalArgumentException.class,()->sdk.comparePlans(base(),bad)).getMessage().contains("candidate"));
            assertTrue(assertThrows(IllegalArgumentException.class,()->sdk.comparePlans(bad,base())).getMessage().contains("original"));
        }
    }
}
