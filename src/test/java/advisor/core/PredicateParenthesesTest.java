package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class PredicateParenthesesTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void removesOnlyRedundantBooleanParentheses(){
        String sql="select '🐱(x)' from t where ((a=1 or b=2)) and ((c=?))";
        var r=sdk.removePredicateParentheses(sql);
        assertEquals("select '🐱(x)' from t where (a=1 or b=2) and c=?",r.candidateSql());
        assertEquals(3,r.evidence().size());
    }
    @Test void neverFusesTokens(){
        var r=sdk.removePredicateParentheses("select a from t WHERE(a=1)AND(b=2)");
        assertEquals("select a from t WHERE a=1 AND b=2",r.candidateSql());
    }
    @Test void andBindsMoreStrongly(){
        var r=sdk.removePredicateParentheses("select a from t where (a=1 and b=2) or c=3");
        assertEquals("select a from t where a=1 and b=2 or c=3",r.candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"select a from t where (a=1 or b=2) and c=3","select a from t where id in (1,2)",
        "select a from t where year(d)=2024","select '(a)' from t","select a from t where a=(1)",
        "delete from t where (a=1)","select a from t where (a=1); delete from t"})
    void noCandidate(String sql){assertThrows(IllegalArgumentException.class,()->sdk.removePredicateParentheses(sql));}
}
