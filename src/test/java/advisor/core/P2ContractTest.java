package advisor.core;

import advisor.mysql.BorrowedConnectionTest.Fake;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class P2ContractTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void noOnlineEntryTouchesJdbcOrFactory(){
        String sql="select id from t where exists(select 1 from u where year(d)=?)";
        var f=new Fake();var c=f.connection();
        for(org.junit.jupiter.api.function.Executable entry:List.<org.junit.jupiter.api.function.Executable>of(
                ()->sdk.analyze(c,sql,AnalyzeOptions.DEFAULT),()->sdk.explain(c,sql),
                ()->sdk.analyzeOwned(()->{throw new AssertionError("opened");},sql,AnalyzeOptions.DEFAULT),
                ()->sdk.explainAnalyze(()->{throw new AssertionError("opened");},sql,VerifyOptions.DEFAULT)))
            assertTrue(assertThrows(IllegalArgumentException.class,entry).getMessage().contains("未绑定"));
        assertEquals(0,f.calls);
        var offline=sdk.analyzeExplain(sql,SqlRulesTest.PLAN);
        assertTrue(offline.findings().getFirst().recommendation().contains("参数"));
    }
    @Test void quotedQuestionMarkIsData()throws Exception{
        var f=new Fake();f.expectedSql="select 'it''s ?' from t";
        assertEquals(f.plan,sdk.explain(f.connection(),f.expectedSql));
    }
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "where year(d)=2024|timestamp|TIMESTAMP","where year(d)=9999|date|9998",
        "where year(d)=2024 or year(d)=2025|date|多个","where year(d)=2024 and exists(select 1)|date|查询块"})
    void reasonsExplainEmptyCandidates(String where,String type,String reason){
        var r=YearRangeRewriteTest.report("select * from t "+where,type);
        assertTrue(r.rewriteCandidates().isEmpty());
        assertTrue(r.warnings().stream().anyMatch(w->w.contains(reason)),r.warnings().toString());
    }
    @Test void missingMetadataVersusSuccessfulRewrite(){
        assertTrue(sdk.analyzeExplain(YearRangeRewriteTest.SQL,SqlRulesTest.PLAN).warnings().stream().anyMatch(w->w.contains("元数据")));
        assertTrue(YearRangeRewriteTest.report(YearRangeRewriteTest.SQL,"datetime").warnings().isEmpty());
    }
    @Test void inclusiveRangeUsesSameIndexFiltersAsStrictRange(){
        var sql="select * from t where a=1 and b>=2";
        var expected=IndexAdvisorTest.candidates(sql.replace(">=",">"),List.of());
        assertEquals(List.of("a","b"),expected.getFirst().columns());
        assertEquals(expected,IndexAdvisorTest.candidates(sql,List.of()));
        assertTrue(IndexAdvisorTest.candidates(sql,List.of(List.of("a","b"))).isEmpty());
    }
}
