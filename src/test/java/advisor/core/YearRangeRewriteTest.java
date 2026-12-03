package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class YearRangeRewriteTest {
    static final String SQL="SELECT 'YEAR(o.d)=2024' FROM t o WHERE YEAR(o.d)=2024 OR o.id=0 ORDER BY o.id;";
    static AnalysisReport report(String sql,String type){
        var m=new MetadataReader(Map.of("t",Map.of("d",type,"id","int")),Map.of("t",List.of()),List.of());
        return MysqlAdvisor.report(SelectGuard.parse(sql),JsonPlanParser.parse("{\"query_block\":{\"message\":\"test\"}}"),AnalyzeOptions.DEFAULT,m);
    }
    @ParameterizedTest @ValueSource(strings={"date","datetime"})
    void replacesOnlyPredicate(String type){
        var r=report(SQL,type);var c=r.rewriteCandidates().getFirst();
        assertEquals("SELECT 'YEAR(o.d)=2024' FROM t o WHERE (o.d >= '2024-01-01' AND o.d < '2025-01-01') OR o.id=0 ORDER BY o.id;",c.candidateSql());
        assertSame(r.findings().getFirst().evidence().getFirst().span(),c.sourceSpan());
        assertEquals("PENDING_VALIDATION",c.status());assertFalse(c.preconditions().isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"year(d)=9999","year(d)=999","year(d)='2024'","2024=year(d)","year(d)>2024","year(d)=2024 or year(d)=2023","year(d)=2024 and exists(select 1)"})
    void shapeCounterexamples(String where){
        var r=report("select id from t where "+where,"date");assertTrue(r.rewriteCandidates().isEmpty());
        assertFalse(r.findings().isEmpty());if(where.contains(" or "))assertEquals(2,r.findings().size());
    }
    @Test void joinAndNonDateTypes(){
        assertTrue(report(SQL,"timestamp").rewriteCandidates().isEmpty());
        assertTrue(report(SQL,"varchar").rewriteCandidates().isEmpty());
        assertTrue(report("select x.id from t x join t y on x.id=y.id where year(x.d)=2024","date").rewriteCandidates().isEmpty());
    }
    @Test void offlineOrParameterNeverProducesSql(){
        var sdk=new MysqlAdvisor();String plan="{\"query_block\":{\"message\":\"test\"}}";
        for(String sql:List.of(SQL,"select id from t where year(d)=?")){
            var r=sdk.analyzeExplain(sql,plan);assertTrue(r.rewriteCandidates().isEmpty());assertFalse(r.findings().isEmpty());
        }
    }
}
