package advisor.mysql;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class DistinctStarTest {
    final StarExpansionTest f=new StarExpansionTest();
    final String sql="SELECT DISTINCT * FROM db.t AS x WHERE x.a>0 ORDER BY x.a";
    @Test void completeCompositeKeyIsVisible() throws SQLException {
        f.ddl="CREATE TABLE `t` (`a` int NOT NULL, `b` int NOT NULL, PRIMARY KEY (`a`,`b`)) ENGINE=InnoDB";
        var r=f.sdk.removeDistinctStar(f.connection("b","a"),sql);
        assertEquals(sql.replace("DISTINCT",""),r.candidateSql());assertEquals("DISTINCT",r.evidence().getFirst().value());
        assertEquals(java.util.List.of("SHOW CREATE TABLE `db`.`t`","SELECT * FROM `db`.`t` LIMIT 0"),f.calls);
        assertEquals(4,f.closed);
    }
    @Test void hiddenKeyPartMeansVisibleRowsMayRepeat(){
        f.ddl="CREATE TABLE t (a int, b int, PRIMARY KEY (a,b)) ENGINE=InnoDB";
        assertThrows(IllegalArgumentException.class,()->f.sdk.removeDistinctStar(f.connection("a"),sql));
    }
    @Test void visibleNotNullIntegerUniqueKeyAlsoProvesDistinct() throws SQLException {
        f.ddl="CREATE TABLE t (k int NOT NULL, a int NOT NULL, b bigint unsigned NOT NULL, PRIMARY KEY(k), UNIQUE KEY uq(a,b)) ENGINE=InnoDB";
        assertEquals(sql.replace("DISTINCT",""),f.sdk.removeDistinctStar(f.connection("b","a"),sql).candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"DATE","DATETIME(6)","DECIMAL(12,2)","BINARY(16)","VARBINARY(255)"})
    void exactValueKeyCanIncludeTemporalDecimalOrBinaryPart(String type) throws SQLException {
        f.ddl="CREATE TABLE t (a INT NOT NULL, b "+type+" NOT NULL, UNIQUE KEY uq(a,b)) ENGINE=InnoDB";
        assertEquals(sql.replace("DISTINCT",""),f.sdk.removeDistinctStar(f.connection("b","a"),sql).candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={
        "CREATE TABLE t (a VARBINARY(256) NOT NULL, UNIQUE KEY k(a)) ENGINE=InnoDB",
        "CREATE TABLE t (a VARBINARY(16), UNIQUE KEY k(a)) ENGINE=InnoDB",
        "CREATE TABLE t (a DATE, UNIQUE KEY k(a)) ENGINE=InnoDB",
        "CREATE TABLE t (a DATETIME(6) COMMENT 'NOT NULL', UNIQUE KEY k(a)) ENGINE=InnoDB",
        "CREATE TABLE t (a DOUBLE NOT NULL, UNIQUE KEY k(a)) ENGINE=InnoDB",
        "CREATE TABLE t (a int, UNIQUE KEY k(a)) ENGINE=InnoDB",
        "CREATE TABLE t (a int COMMENT 'NOT NULL', UNIQUE KEY k(a)) ENGINE=InnoDB",
        "CREATE TABLE t (a int CHECK (a IS NOT NULL), UNIQUE KEY k(a)) ENGINE=InnoDB",
        "CREATE TABLE t (a int NOT NULL, b int, UNIQUE KEY k(a,b)) ENGINE=InnoDB",
        "CREATE TABLE t (a int NOT NULL, UNIQUE KEY k(a)) ENGINE=MRG_MYISAM",
        "CREATE TABLE t (a int NOT NULL, PRIMARY KEY(a)) ENGINE=FEDERATED",
        "CREATE TABLE t (a int NOT NULL, PRIMARY KEY(a))"})
    void nullableOrUnprovedEngineCannotEstablishUniqueness(String ddl){
        f.ddl=ddl;assertThrows(IllegalArgumentException.class,()->f.sdk.removeDistinctStar(f.connection("a","b"),sql));assertEquals(1,f.calls.size());
    }
    @ParameterizedTest @ValueSource(strings={"CREATE TABLE t (a int, UNIQUE KEY uk (a))","CREATE TEMPORARY TABLE t (a int, PRIMARY KEY (a))","CREATE VIEW t AS SELECT 1 AS a"})
    void noVisiblePrimaryKeyProof(String ddl){
        f.ddl=ddl;assertThrows(IllegalArgumentException.class,()->f.sdk.removeDistinctStar(f.connection("a"),sql));
        assertEquals(1,f.calls.size());
    }
    @ParameterizedTest @ValueSource(strings={"select distinct a from t","select * from t","select distinct * from t join u using(a)",
        "select distinct * from t limit 1","select distinct * from t where a=?","select distinct * from (select * from t) q"})
    void rejectsBeforeAnyJdbc(String input){assertThrows(IllegalArgumentException.class,()->f.sdk.removeDistinctStar(f.connection("a"),input));assertTrue(f.calls.isEmpty());}
}
