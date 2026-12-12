package advisor.cli;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
class SoarRulePolicyTest {
    final ObjectMapper json=new ObjectMapper();
    ObjectNode item(String... codes){
        var i=json.createObjectNode();var a=i.putArray("findings");
        for(String c:codes)a.addObject().put("code",c).put("proof","located");
        return i;
    }
    @Test void orderedConflictsUseTheRemainingSetAndPreserveOriginalEvidence(){
        var i=item("SUB.001","ARG.005","JOI.006","SUB.004","KEY.007","KEY.002","JOI.002","JOI.008","JOI.007","KWR.001","ERR.000");
        SoarRulePolicy.apply(i,List.of());
        assertEquals(5,i.withArray("findings").size());assertEquals(6,i.withArray("suppressedFindings").size());
        assertEquals("located",i.path("suppressedFindings").get(0).path("finding").path("proof").asText());
        assertTrue(i.path("suppressedFindings").toString().contains("SUB.001"));
    }
    @Test void ignoreBeforeMergingAndDoNotTurnEmptyOrOkIntoWildcards(){
        var i=item("SUB.001","ARG.005","OK","COL.011","SUB.004");
        SoarRulePolicy.apply(i,List.of("SUB.*","OK","*"));
        assertEquals(List.of("ARG.005","OK","COL.011"),i.withArray("findings").findValuesAsText("code"));
    }

    @Test void numericComparisonKeepsNativeIdButObeysFixedIgnore(){
        var i=item("IMPLICIT_NUMERIC_COMPARISON");SoarRulePolicy.apply(i,List.of("ARG.003"));
        assertTrue(i.path("findings").isEmpty());
        var f=i.at("/suppressedFindings/0/finding");assertEquals("ARG.003",f.path("code").asText());
        assertEquals("IMPLICIT_NUMERIC_COMPARISON",f.path("nativeCode").asText());
        assertEquals("located",f.path("proof").asText());
    }
    @Test void policyIsOptionalAndDoesNotChangeRankingOrOpenJdbc() throws Exception {
        String path=java.nio.file.Path.of(getClass().getResource("/workload/json.fixture.json").toURI()).toString();
        java.util.function.Function<String[],String> run=args->{
            var out=new java.io.StringWriter();var err=new java.io.StringWriter();
            assertEquals(0,Main.run(args,new java.io.StringReader(""),new java.io.PrintWriter(out,true),
                new java.io.PrintWriter(err,true),(a,b,c)->{throw new AssertionError("JDBC");}),err.toString());
            return out.toString();
        };
        var base=List.of("workload","--digest",path,"--format","json");
        var args=new ArrayList<>(base);args.addAll(List.of("--soar-rule-policy","--soar-ignore-rules","CLA.*"));
        var before=json.readTree(run.apply(base.toArray(String[]::new)));
        var after=json.readTree(run.apply(args.toArray(String[]::new)));
        assertFalse(before.has("rulePolicy"));assertTrue(after.has("rulePolicy"));
        for(int i=0;i<before.path("items").size();i++)
            for(String k:List.of("rank","checksum","calls","totalSeconds","sourceClassPath"))
                assertEquals(before.path("items").get(i).get(k),after.path("items").get(i).get(k));
        var item=after.at("/items/0");
        assertTrue(item.path("suppressedFindings").toString().contains("CLA.015"));
        assertFalse(item.path("findings").toString().contains("CLA.015"));
    }
}
