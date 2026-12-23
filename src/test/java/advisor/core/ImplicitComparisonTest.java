package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImplicitComparisonTest {
    static final String CODE="IMPLICIT_NUMERIC_COMPARISON";
    @ParameterizedTest @ValueSource(strings={"x.d=10","10=x.d"})
    void reportsActualPredicate(String predicate){
        String sql="select x.id from t x where "+predicate;
        var r=YearRangeRewriteTest.report(sql,"varchar");
        var hit=r.findings().stream().filter(f->CODE.equals(f.code())).findFirst().orElseThrow();
        var evidence=hit.evidence().getFirst();
        assertEquals("varchar",evidence.value());
        assertEquals(predicate,sql.substring(evidence.span().start(),evidence.span().end()));
        assertTrue(r.rewriteCandidates().isEmpty());
        assertTrue(r.indexCandidates().isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"select id from t where id=10","select id from t where d='10'",
        "select id from t where d=?","select x.id from t x join t y on x.id=y.id where d=10"})
    void noGuess(String sql){
        assertFalse(YearRangeRewriteTest.report(sql,"varchar").findings().stream().anyMatch(f->CODE.equals(f.code())));
    }
    @Test void stringEqualityCanUseTheStringIndex(){
        var report=YearRangeRewriteTest.report("select id from t where d='10'","varchar");
        assertEquals(java.util.List.of("d"),report.indexCandidates().getFirst().columns());
    }
    @ParameterizedTest @ValueSource(strings={"x.d<10","10>=x.d","x.d<>10","x.d IN (10,20)"})
    void characterVsNumbersAcrossComparisonForms(String p){
        String sql="SELECT x.id FROM t x WHERE "+p;
        var r=YearRangeRewriteTest.report(sql,"varchar");
        var hits=r.findings().stream().filter(h->CODE.equals(h.code())).toList();
        assertEquals(1,hits.size());var s=hits.getFirst().evidence().getFirst().span();
        assertEquals(p,sql.substring(s.start(),s.end()));assertTrue(r.rewriteCandidates().isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"x.id='001'","'3'<=x.id","x.id IN ('2','3')"})
    void quotedNumbersAreNotAnInstructionToStripQuotes(String p){
        var r=YearRangeRewriteTest.report("SELECT x.id FROM t x WHERE "+p,"date");
        assertEquals(1,r.findings().stream().filter(h->"ARG.003".equals(h.code())).count());
        assertTrue(r.rewriteCandidates().isEmpty());
    }
    @Test void noMetadata(){
        var r=new MysqlAdvisor().analyzeExplain("select id from t where d=10","{\"query_block\":{\"message\":\"test\"}}");
        assertFalse(r.findings().stream().anyMatch(f->CODE.equals(f.code())));
    }

    @ParameterizedTest @ValueSource(strings={"d BETWEEN 1 AND 9","d NOT BETWEEN 1 AND 9"})
    void rangeReportsOneConversionAtTheWholePredicate(String condition){
        var sql="SELECT id FROM t WHERE "+condition;
        var report=YearRangeRewriteTest.report(sql,"varchar");
        var hits=report.findings().stream().filter(f->CODE.equals(f.code())).toList();
        assertEquals(1,hits.size());
        var span=hits.getFirst().evidence().getFirst().span();
        assertEquals(condition,sql.substring(span.start(),span.end()));
        assertTrue(report.indexCandidates().isEmpty());
        assertFalse(YearRangeRewriteTest.report(sql,"int").findings().stream().anyMatch(f->CODE.equals(f.code())));
    }
}
