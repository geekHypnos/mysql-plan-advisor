package advisor.mysql;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class UpdateKeyReviewTest {
    final StarExpansionTest f=new StarExpansionTest();
    @Test void checksAssignmentTargetsNotReadColumns(){
        f.ddl="CREATE TABLE t (a int, b int, v int, PRIMARY KEY(a,b))";
        String sql="UPDATE db.t x SET x.b=2, v=a WHERE x.a=1";
        var hits=f.sdk.reviewUpdateKey(f.connection(),sql);
        assertEquals(1,hits.size());assertEquals("CLA.016",hits.getFirst().code());
        var e=hits.getFirst().evidence().getFirst();assertEquals("x.b",sql.substring(e.span().start(),e.span().end()));
        assertEquals(java.util.List.of("SHOW CREATE TABLE `db`.`t`"),f.calls);assertEquals(2,f.closed);
        assertTrue(f.sdk.reviewUpdateKey(f.connection(),"update t set v=a where b=1").isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"update t set id=?","update t x join u y on x.id=y.id set t.id=1","delete from t",
        "update t set u.id=1","update t set id=1; update u set id=2"})
    void refusesBeforeJdbc(String sql){
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewUpdateKey(f.connection(),sql));assertTrue(f.calls.isEmpty());
    }
    @Test void joinedUpdateBindsLeftSidesOnlyAndReadsEachDefinitionOnce(){
        f.definitions=java.util.Map.of("SHOW CREATE TABLE `t`","CREATE TABLE t(id INT PRIMARY KEY, v INT)",
                "SHOW CREATE TABLE `u`","CREATE TABLE u(id INT, tag INT, PRIMARY KEY(tag))");
        String sql="UPDATE t a JOIN u b ON a.id=b.id SET a.v=b.tag, b.id=a.id, tag=2";
        var hits=f.sdk.reviewUpdateKey(f.connection(),sql);
        assertEquals(1,hits.size());
        assertEquals("tag",hits.getFirst().evidence().getFirst().value());
        assertEquals(java.util.List.of("SHOW CREATE TABLE `t`","SHOW CREATE TABLE `u`"),f.calls);
    }
    @Test void samePhysicalKeyDoesNotMakeAnUnqualifiedSelfJoinTargetUnambiguous(){
        f.ddl="CREATE TABLE t(id INT PRIMARY KEY, v INT)";
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewUpdateKey(f.connection(),
                "UPDATE t a JOIN t b USING(id) SET id=2"));
        assertEquals(java.util.List.of("SHOW CREATE TABLE `t`"),f.calls);
    }
    @Test void failsClosedOnTemporaryOrMissingMetadata(){
        f.temporary=true;
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewUpdateKey(f.connection(),"update t set id=1"));
        assertEquals(1,f.calls.size());
        f.temporary=false;f.ddl=null;
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewUpdateKey(f.connection(),"update t set id=1"));
        assertEquals(4,f.closed);
    }
}
