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
