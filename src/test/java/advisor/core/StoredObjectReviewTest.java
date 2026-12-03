package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class StoredObjectReviewTest {
    private final MysqlAdvisor sdk=new MysqlAdvisor();

    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "CREATE TRIGGER t1 AFTER INSERT ON work FOR EACH ROW INSERT INTO time VALUES(NOW());|FUN.007|t1",
        "CREATE PROCEDURE simpleproc (OUT param1 INT)|FUN.008|simpleproc",
        "CREATE FUNCTION hello (s CHAR(20));|FUN.009|hello",
        "CREATE FUNCTION db.hello(s CHAR(20)) RETURNS CHAR(20) RETURN s;|FUN.009|db.hello",
        "CREATE DEFINER='svc'@'localhost' PROCEDURE `db`.`日结`() BEGIN SELECT 'body secret;'; SELECT 2; END;|FUN.008|`db`.`日结`",
        "CREATE DEFINER=CURRENT_USER() TRIGGER tr BEFORE UPDATE ON t FOR EACH ROW SET NEW.x=0|FUN.007|tr",
        "CREATE TRIGGER tr AFTER INSERT ON t FOR EACH ROW BEGIN IF NEW.x=1 THEN INSERT INTO audit_t VALUES(1); END IF; END;|FUN.007|tr",
        "CREATE PROCEDURE p() BEGIN BEGIN SELECT CASE WHEN 1 THEN 1 ELSE 2 END; END; END|FUN.008|p",
        "CREATE /* create trigger fake */ FUNCTION IF NOT EXISTS f() RETURNS INT RETURN 1|FUN.009|f",
        "CREATE PROCEDURE p() COMMENT 'BEGIN end;' SELECT '; DROP TABLE x'|FUN.008|p"})
    void identifiesOnlyTheDeclaredObject(String sql,String code,String name){
        var hits=sdk.reviewMutationSql(sql);
        assertEquals(1,hits.size());var hit=hits.getFirst();assertEquals(code,hit.code());
        var e=hit.evidence().getFirst();assertEquals(name,e.value());assertEquals(name,sql.substring(e.span().start(),e.span().end()));
        assertFalse(hit.toString().contains("body secret"));assertFalse(hit.toString().contains("localhost"));
        assertThrows(IllegalArgumentException.class,()->sdk.analyzeOwned(()->{throw new AssertionError("JDBC");},sql,AnalyzeOptions.DEFAULT));
    }
    @ParameterizedTest @ValueSource(strings={"CREATE PROCEDURE p() SELECT 1; DROP TABLE t",
        "CREATE FUNCTION f() RETURNS INT RETURN 1; SELECT 2","CREATE PROCEDURE p() BEGIN SELECT 1; END; SELECT 3",
        "CREATE PROCEDURE p() BEGIN SELECT 1;","CREATE TRIGGER t1 AFTER INSERT ON t FOR EACH ROW",
        "CREATE PROCEDURE p(OUT x INT","CREATE TRIGGER t1 ON t SET NEW.x=1","CREATE PROCEDURE ()",
        "CREATE /*!80000 DEFINER='u' */ PROCEDURE p() SELECT 1",
        "DELIMITER $$ CREATE PROCEDURE p() BEGIN SELECT 1; END $$"})
    void refusesUnknownBoundaries(String sql){assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql(sql));}
    @ParameterizedTest @ValueSource(strings={"CREATE TABLE t(a varchar(40) COMMENT 'CREATE TRIGGER t1')",
        "CREATE VIEW v AS SELECT 'CREATE PROCEDURE p()' AS x","UPDATE t SET x='CREATE FUNCTION f()'"})
    void neverMatchesNamesInsideOtherSql(String sql){
        assertTrue(sdk.reviewMutationSql(sql).stream().noneMatch(f->java.util.Set.of("FUN.007","FUN.008","FUN.009").contains(f.code())));
    }
}
