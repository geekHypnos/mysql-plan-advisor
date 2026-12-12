package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class DmlOrderRewriteTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @ValueSource(strings={
        "update t set s='🐱 ORDER BY' where id=?",
        "delete from t where id in (select id from u order by id limit 2)"})
    void preservesEverythingOutsideOuterOrdering(String prefix){
        String sql=prefix+" ORDER BY t.id DESC, s ASC /* tail */;";
        var c=sdk.removeDmlOrderBy(sql,true);
        assertEquals(prefix+"  /* tail */;",c.candidateSql());
        assertEquals("ORDER BY t.id DESC, s ASC",c.evidence().getFirst().value());
        assertEquals("PENDING_VALIDATION",c.status());
    }
    @Test void directExistsCanLoseItsOwnPureOrderingWithoutTouchingDeeperQueries(){
        String start="DELETE FROM t WHERE EXISTS (SELECT 1 FROM u WHERE u.k=t.k AND EXISTS (SELECT 1 FROM v ORDER BY v.z LIMIT 1) ";
        String sql=start+"ORDER BY u.k DESC) ORDER BY t.k;";
        var c=sdk.removeDmlOrderBy(sql,true);
        assertEquals(start+") ;",c.candidateSql());
        assertEquals(java.util.List.of("ORDER BY u.k DESC","ORDER BY t.k"),c.evidence().stream().map(Evidence::value).toList());
    }
    @Test void booleanSiblingsAndMembershipKeepTheirOwnOrderingBoundaries(){
        String sql="UPDATE t SET flag=? WHERE (a IN (SELECT k FROM u ORDER BY u.k) OR "+
                "NOT EXISTS (SELECT 1 FROM v ORDER BY v.z)) AND NOT EXISTS (SELECT k FROM w ORDER BY k LIMIT 1) ORDER BY id";
        var c=sdk.removeDmlOrderBy(sql,true);
        assertEquals("UPDATE t SET flag=? WHERE (a IN (SELECT k FROM u ) OR "+
                "NOT EXISTS (SELECT 1 FROM v )) AND NOT EXISTS (SELECT k FROM w ORDER BY k LIMIT 1) ",c.candidateSql());
        assertEquals(java.util.List.of("ORDER BY u.k","ORDER BY v.z","ORDER BY id"),c.evidence().stream().map(Evidence::value).toList());
    }
    @Test void scalarAndFunctionOrderingStayUntouchedNextToEligibleSibling(){
        String sql="DELETE FROM t WHERE a=(SELECT k FROM u ORDER BY z) AND EXISTS (SELECT 1 FROM v ORDER BY rand()) "+
                "AND a NOT IN (SELECT k FROM w ORDER BY k)";
        assertEquals(sql.replace("w ORDER BY k","w "),sdk.removeDmlOrderBy(sql,true).candidateSql());
    }
    @Test void innerOnlyOrdering(){
        var c=sdk.removeDmlOrderBy("UPDATE t SET a=1 WHERE NOT EXISTS (SELECT 1 FROM u ORDER BY k)",true);
        assertEquals("UPDATE t SET a=1 WHERE NOT EXISTS (SELECT 1 FROM u )",c.candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"SELECT 1 FROM u ORDER BY k LIMIT 1","SELECT 1 FROM u ORDER BY rand()",
            "SELECT 1 FROM u ORDER BY ?","SELECT 1 FROM u ORDER BY k FOR UPDATE"})
    void innerOrderingNotAdmitted(String inner){
        assertThrows(IllegalArgumentException.class,()->sdk.removeDmlOrderBy("DELETE FROM t WHERE EXISTS ("+inner+")",true));
    }
    @Test void contractRequired(){
        assertThrows(IllegalArgumentException.class,()->sdk.removeDmlOrderBy("update t set id=id+1 order by id desc",false));
    }
    @ParameterizedTest @ValueSource(strings={"t.due_at IS NULL DESC, id","id ASC, due_at IS NOT NULL"})
    void removesPureNullPlacementKeys(String keys){
        String prefix="UPDATE t SET flag=1 WHERE flag=0 ";
        var result=sdk.removeDmlOrderBy(prefix+"ORDER BY "+keys+";",true);
        assertEquals(prefix+";",result.candidateSql());
        assertEquals("ORDER BY "+keys,result.evidence().getFirst().value());
    }
    @ParameterizedTest @ValueSource(strings={
        "update t set s=1 order by id limit 3","delete from t order by id limit 0",
        "delete from t where id in (select id from u order by id limit 1)",
        "delete from t order by rand()","update t set s=1 order by ?",
        "delete from t order by id, rand() IS NULL","delete from t order by id IS NULL LIMIT 2",
        "select id from t order by id","delete t from t join u using(id) order by id",
        "delete from t order by id; delete from u","delete /*!80000 quick */ from t order by id"})
    void noCandidate(String sql){assertThrows(IllegalArgumentException.class,()->sdk.removeDmlOrderBy(sql,true));}
}
