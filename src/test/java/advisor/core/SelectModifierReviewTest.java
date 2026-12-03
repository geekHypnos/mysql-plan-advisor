package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class SelectModifierReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "select SQL_CALC_FOUND_ROWS id from t limit 2|KWR.001|true",
        "select 'SQL_CALC_FOUND_ROWS' from t|KWR.001|false",
        "select SQL_NO_CACHE id from t|ARG.010|true","select id from t force index (idx_t)|ARG.010|true",
        "select a.id from a straight_join b on a.id=b.id|ARG.010|true","select 'force index' from t|ARG.010|false",
        "select sum(t.a) from t|FUN.006|true","select coalesce(sum(t.a),0) from t|FUN.006|false",
        "select a from t having sum(a)>1|FUN.006|false","select sum(a),ifnull(sum(b),0) from t|FUN.006|true",
        "select x.a from t x join u y on x.a=y.b group by x.a,y.b|CLA.006|true",
        "select x.a from t x join u y on x.a=y.b group by x.a order by y.b|CLA.006|true",
        "select x.a from t x join u y on x.a=y.b order by x.a,y.b|CLA.006|true",
        "select x.a from t x order by x.a,missing.b|CLA.006|false",
        "select x.a from t x order by x.a,b|CLA.006|false",
        "select x.a from t x where exists(select y.b from u y order by y.b) order by x.a|CLA.006|false"})
    void review(String sql,String code,boolean expected){
        var hits=new MysqlAdvisor().reviewSql(sql).stream().filter(f->code.equals(f.code())).toList();
        assertEquals(expected?1:0,hits.size());
        for(var hit:hits){var e=hit.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));}
    }
}
