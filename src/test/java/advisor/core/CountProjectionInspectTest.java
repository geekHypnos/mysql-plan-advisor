package advisor.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CountProjectionInspectTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    static final String PLAN="{\"query_block\":{\"table\":{\"table_name\":\"trips\",\"access_type\":\"const\"}}}";
    @Test void separateProjectionFromGrouping(){
        for(String sql:new String[]{
                "SELECT route FROM trips WHERE YEAR(d)=2021 GROUP BY route",
                "SELECT COUNT(*) AS n FROM trips WHERE YEAR(d)=2021",
                "SELECT route,COUNT(*) FROM trips WHERE YEAR(d)=2021 GROUP BY route"}){
            var report=sdk.analyzeExplain(sql,PLAN);
            var e=report.findings().stream().filter(f->f.code().equals("NON_SARGABLE_PREDICATE")).findFirst().orElseThrow().evidence().getFirst();
            assertEquals("YEAR(d)=2021",sql.substring(e.span().start(),e.span().end()));
            assertTrue(report.rewriteCandidates().isEmpty());
        }
        assertTrue(sdk.analyzeExplain("SELECT route,COUNT(*) FROM trips WHERE d >= '2021-01-01' AND d < '2022-01-01' GROUP BY route",PLAN).findings().isEmpty());
    }
    @Test void groupedCountInExplainOnly(){
        var q="SELECT route,COUNT(*) FROM trips WHERE YEAR(d)=2021 GROUP BY route";
        assertNotNull(SelectGuard.parseForAnalysis(q));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline(q));
        assertThrows(UnboundParameterException.class,()->SelectGuard.parseForAnalysis(q.replace("2021","?")));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseForAnalysis(q.replace("COUNT(*)","COUNT(DISTINCT d)")));
    }
    @Test void noNewExecutionOrGeneralAggregateSupport(){
        String sql="SELECT COUNT(*) FROM trips";
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,sql));
        assertThrows(IllegalArgumentException.class,()->sdk.analyzeOwned(()->{throw new AssertionError();},sql,AnalyzeOptions.DEFAULT));
        assertThrows(IllegalArgumentException.class,()->sdk.explainAnalyze(()->{throw new AssertionError();},sql,VerifyOptions.DEFAULT));
        for(String bad:new String[]{"COUNT(DISTINCT route)","COUNT(route)","SUM(route)","COUNT(*) OVER ()"})
            assertThrows(IllegalArgumentException.class,()->sdk.analyzeExplain("SELECT "+bad+" FROM trips",PLAN));
    }
}
