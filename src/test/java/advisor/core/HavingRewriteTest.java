package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class HavingRewriteTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void changesOnlyClauseKeywordWithoutWhere(){
        var r=sdk.pushHaving("SELECT id FROM t HAVING id>? ORDER BY id");
        assertEquals("SELECT id FROM t WHERE id>? ORDER BY id",r.candidateSql());
        assertEquals("HAVING id>?",r.evidence().getFirst().value());
    }
    @Test void protectsBothDisjunctions(){
        String sql="SELECT x.a,x.b FROM t x WHERE x.a=1 OR x.a=2 HAVING x.b='🐱' OR x.b=?;";
        assertEquals("SELECT x.a,x.b FROM t x WHERE (x.a=1 OR x.a=2) AND (x.b='🐱' OR x.b=?);",sdk.pushHaving(sql).candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"id NOT IN (2,2,?)","id NOT IN (2,NULL)","id IN (NULL)","id IN ('a',NULL)"})
    void movesMembershipWithoutDroppingNullsOrChangingBindings(String term){
        var sql="SELECT id FROM t WHERE id=? OR id=? HAVING "+term;
        var candidate=sdk.pushHaving(sql);
        assertEquals("SELECT id FROM t WHERE (id=? OR id=?) AND ("+term+")",candidate.candidateSql());
        assertEquals("HAVING "+term,candidate.evidence().getFirst().value());
    }
    @ParameterizedTest @ValueSource(strings={"id NOT IN (SELECT id FROM u)","id IN ('1',2,NULL)","id NOT IN (other)"})
    void rejectsUnprovedMembershipLists(String term){
        assertThrows(IllegalArgumentException.class,()->sdk.pushHaving("SELECT id FROM t HAVING "+term));
    }
    @ParameterizedTest @ValueSource(strings={"select a as b from t having b=2","select a from t having b=2",
        "select count(*) from t having count(*)>0","select a from t group by a having a=1",
        "select t.a from t join u using(a) having t.a=1","select a from t having u.a=1",
        "select a from t having rand()>0","select a from t","select a from t having a=1 limit 1","select a from t having a=1; delete from t"})
    void refusesUnprovedBindingsAndGroups(String sql){assertThrows(IllegalArgumentException.class,()->sdk.pushHaving(sql));}
}
