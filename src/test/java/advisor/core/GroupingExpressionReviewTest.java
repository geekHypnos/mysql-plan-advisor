package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class GroupingExpressionReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "select a-b from t order by a-b|CLA.009|a-b",
        "select a from t group by a,(a+b)|CLA.010|(a+b)",
        "select a from t group by (a + b)*2|CLA.010|(a + b)*2",
        "select a from t group by (/*x*/ a+b /*end*/) * 2|CLA.010|(/*x*/ a+b /*end*/) * 2",
        "select lower(a) as k from t order by k|CLA.009|k",
        "select a from t group by lower(a)|CLA.010|lower(a)",
        "select t.* as k from t|ALI.002|t.* as k"})
    void pointsToUse(String sql,String code,String expected){
        var hits=new MysqlAdvisor().reviewSql(sql).stream().filter(f->code.equals(f.code())).toList();
        assertEquals(1,hits.size()); var span=hits.getFirst().evidence().getFirst().span();
        assertEquals(expected,sql.substring(span.start(),span.end()));
    }
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "select a-b as k from t order by t.k|CLA.009",
        "select a-b as k from t group by k|CLA.010",
        "select a-b as k from t where exists(select x from u order by k)|CLA.009",
        "select a-b as k, a as k from t order by k|CLA.009",
        "select a-b as k, k from t order by k|CLA.009",
        "select a from t order by 1|CLA.009",
        "select '*' as k from t|ALI.002","select t.* from t|ALI.002"})
    void noGuess(String sql,String code){
        assertFalse(new MysqlAdvisor().reviewSql(sql).stream().anyMatch(f->code.equals(f.code())));
    }
}
