package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class WhereExpressionReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "select a from t where a=? or (3=4 and a<2)|RES.006|3=4",
        "select a from t where a between 10 and 2|RES.006|a between 10 and 2",
        "select a from t where 0|RES.006|0","select a from t where 7|RES.007|7",
        "select a from t where 18446744073709551615>2|RES.007|18446744073709551615>2",
        "select a from t where 3<>2|RES.007|3<>2",
        "select a from t where a=a|RES.007|-","select a from t where a not between 10 and 2|RES.006|-",
        "select a from t where a between 2 and 2|RES.006|-","select a from t where 'A'='a'|RES.006|-",
        "select a from t where ?=?|RES.007|-","select 1=1 from t|RES.007|-",
        "select a from t where (a=b)=c|RES.009|(a=b)=c","select a from t where a=b and b=c|RES.009|-",
        "select a from t where year(d)=2026|FUN.001|year(d)=2026",
        "select a from t where a+1>3|FUN.001|a+1>3",
        "select year(d) from t where a>3|FUN.001|-","select a from t where a=abs(3)|FUN.001|-"})
    void evidence(String sql,String code,String expected){
        var hits=new MysqlAdvisor().reviewSql(sql).stream().filter(f->code.equals(f.code())).toList();
        if(expected.equals("-"))assertTrue(hits.isEmpty());
        else{assertEquals(1,hits.size());var e=hits.getFirst().evidence().getFirst();
            assertEquals(expected,e.value());assertEquals(expected,sql.substring(e.span().start(),e.span().end()));}
    }
}
