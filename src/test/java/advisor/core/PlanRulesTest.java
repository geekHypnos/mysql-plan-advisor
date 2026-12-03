package advisor.core;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class PlanRulesTest {
    private static final AnalyzeOptions LIMITS = new AnalyzeOptions(100, 10);
    private static List<Finding> findings(String body) {
        return StaticRules.run(JsonPlanParser.parse("{\"query_block\":{" + body + "}}"), LIMITS);
    }
    private static String table(String fields) {
        return "\"table\":{\"table_name\":\"t\"" + (fields.isEmpty() ? "" : "," + fields) + "}";
    }
    private static boolean has(List<Finding> findings, String code) {
        return findings.stream().anyMatch(f -> f.code().equals(code));
    }
    @ParameterizedTest @CsvSource({"ALL,99,false","ALL,100,true","ALL,101,true","range,100,false"})
    void scanBoundary(String access,long rows,boolean expected) {
        assertEquals(expected,has(findings(table("\"access_type\":\""+access+"\",\"rows_examined_per_scan\":"+rows)),"FULL_TABLE_SCAN"));
    }
    @ParameterizedTest @CsvSource({"99,0,false","100,10,true","100,10.01,false","101,9.99,true"})
    void filteringRequiresBothThresholds(long rows,double percent,boolean expected) {
        assertEquals(expected,has(findings(table("\"rows_examined_per_scan\":"+rows+",\"filtered\":"+percent)),"LOW_FILTER_EFFICIENCY"));
    }
    @Test void missingMetricsDoNotActAsZero() {
        for(String fields:List.of("", "\"access_type\":\"ALL\"", "\"filtered\":0", "\"rows_examined_per_scan\":999"))
            assertTrue(findings(table(fields)).isEmpty());
    }
    @Test void indexRequiresCandidatesAndNoChosenKey() {
        assertTrue(has(findings(table("\"possible_keys\":[\"ix\"]")),"INDEX_NOT_CHOSEN"));
        for(String fields:List.of("", "\"possible_keys\":[]", "\"possible_keys\":[\"ix\"],\"key\":\"ix\""))
            assertFalse(has(findings(table(fields)),"INDEX_NOT_CHOSEN"));
    }
    @Test void sortAndTempFlagsAreIndependent() {
        for(String flag:List.of("using_filesort","using_temporary_table")) {
            for(boolean value:List.of(true,false)) {
                var hits=findings("\"ordering_operation\":{\""+flag+"\":"+value+","+table("")+"}");
                assertEquals(value?1:0,hits.size());
                if(value) {
                    assertEquals(flag.equals("using_filesort")?"FILESORT":"TEMPORARY_TABLE",hits.getFirst().code());
                    assertTrue(hits.getFirst().evidence().contains(Evidence.plan("root/ordering_operation",flag,true,"boolean")));
                }
            }
        }
        assertTrue(findings("\"ordering_operation\":{"+table("")+"}").isEmpty());
    }
    @Test void materializationIsEvidenceEvenWithoutFlag() {
        var hits=findings(table("\"materialized_from_subquery\":{\"query_block\":{"+table("")+"}}"));
        assertEquals(List.of("TEMPORARY_TABLE"),hits.stream().map(Finding::code).toList());
        assertTrue(hits.getFirst().evidence().stream().anyMatch(e->e.path().equals("root/table/materialized_from_subquery")));
    }
    @Test void scansAreEvaluatedPerNodeAndReturnTypedEvidence() {
        var hits=findings("\"nested_loop\":[{"+table("\"access_type\":\"ALL\",\"rows_examined_per_scan\":99")+"},{"+table("\"access_type\":\"ALL\",\"rows_examined_per_scan\":100")+"}]");
        assertEquals(1,hits.size());
        assertTrue(hits.getFirst().evidence().contains(Evidence.plan("root/nested_loop[1]/table","rows_examined_per_scan",100L,"rows")));
    }
    @Test void optionsRejectInvalidThresholds(){
        assertThrows(IllegalArgumentException.class,()->new AnalyzeOptions(0,10));
        for(double p:new double[]{-1,101,Double.NaN}) assertThrows(IllegalArgumentException.class,()->new AnalyzeOptions(1,p));
    }
}
