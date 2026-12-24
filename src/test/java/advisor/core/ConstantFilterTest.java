package advisor.core;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class ConstantFilterTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void preservesNullableOrAndParameterOrder(){
        String sql="select '🐱' from t where (9>2) AND (a=? or b=?) AND 3=3 AND c<4";
        var r=sdk.removeTrueFilters(sql);
        assertEquals("select '🐱' from t where (a=? or b=?) AND c<4",r.candidateSql());
        assertEquals(2,r.evidence().size());
    }
    @Test void aBareNonzeroIntegerIsTrueButZeroIsNot(){
        assertEquals("select a from t where id=?",sdk.removeTrueFilters("select a from t where 7 and id=?").candidateSql());
        assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters("select a from t where 0"));
    }
    @Test void unsignedBusinessIdsAreNotRoundedOrNarrowedDuringPredicateReview(){
        String max="18446744073709551615", prev="18446744073709551614";
        String filter="id="+max;
        var r=sdk.removeTrueFilters("select id from t where "+max+">"+prev+" and "+filter);
        assertEquals("select id from t where "+filter,r.candidateSql());
        assertEquals(max+">"+prev,r.evidence().getFirst().value());
        assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters(
                "select id from t where "+prev+">"+max+" and "+filter));
        assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters(
                "select id from t where 18446744073709551616>0 and id=?"));
    }
    @Test void allTrueDropsOnlyOuterWhere(){
        String sql="select a from (select a from t where id=1) x where 2>=2 and 3<5 order by a;";
        assertEquals("select a from (select a from t where id=1) x order by a;",sdk.removeTrueFilters(sql).candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"select a from t where a=a","select a from t where 1=0","select a from t where ?=?",
        "select a from t where 'x'='X'","select a from t where a=1 or 1=1","select a from t","delete from t where 1=1"})
    void noGuess(String sql){assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters(sql));}
    @Test void neverMoveAnOuterJoinCondition(){
        var q="select x.id from t x left join u y on ";
        assertEquals(q+"x.id=y.id",sdk.removeTrueFilters(q+"1=1 AND x.id=y.id").candidateSql());
        assertEquals(q+"0",sdk.removeTrueFilters(q+"1=1 AND 1=0").candidateSql());
        assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters(q+"1=1 AND NULL"));
        assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters(q+"NOT (NULL)"));
    }
}
