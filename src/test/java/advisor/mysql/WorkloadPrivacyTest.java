package advisor.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadPrivacyTest {
    static void assertNoProbeLiteral(JsonNode item) {
        JsonNode copy=item.deepCopy();
        JsonNode m=copy.path("measurement");
        for(String side:List.of("before","after")){
            JsonNode s=m.path(side);
            ignoreFraction(s,"serverMsMedian");
            for(JsonNode round:s.path("rounds")) ignoreFraction(round,"serverMs");
        }
        ignoreFraction(m,"measuredSpeedup");
        for(String field:List.of("serverMs","serverMsPct","rowsExaminedPct"))
            ignoreFraction(m.path("changeAfterMinusBefore"),field);
        assertFalse(copy.toString().contains("4711"),"Public report contains probe literal");
    }

    // Only remove fractional metrics at known paths, never strings or integer-valued literals.
    private static void ignoreFraction(JsonNode parent,String field) {
        JsonNode value=parent.path(field);
        if(value.isFloatingPointNumber() && value.asDouble()!=Math.rint(value.asDouble()))
            ((ObjectNode)parent).remove(field);
    }

    @Test void fractionalTimingIsNotSql() throws Exception {
        var item=WorkloadReleaseIT.M.readTree("""
            {"measurement":{"before":{"rounds":[{"serverMs":0.147115}]},"after":{"serverMsMedian":0.04711},
            "measuredSpeedup":1.4711,"changeAfterMinusBefore":{"serverMsPct":-2.4711}}}
            """);
        assertNoProbeLiteral(item);
        assertEquals(0.147115,item.at("/measurement/before/rounds/0/serverMs").doubleValue());
    }

    @Test void realLeaksStillFail() throws Exception {
        for(String json:List.of("{\"sql\":\"bucket=4711\"}","{\"key4711\":true}","{\"value\":4711}",
                "{\"serverMs\":0.147115}","{\"measurement\":{\"measuredSpeedup\":4711.0}}",
                "{\"measurement\":{\"after\":{\"rounds\":[{\"serverMs\":\"4711\"}]}}}")){
            var item=WorkloadReleaseIT.M.readTree(json);
            assertThrows(AssertionError.class,()->assertNoProbeLiteral(item));
        }
    }
}
