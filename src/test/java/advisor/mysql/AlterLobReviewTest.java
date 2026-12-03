package advisor.mysql;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class AlterLobReviewTest {
    final StarExpansionTest f=new StarExpansionTest();
    @Test void countsResultingDefinitionNotJustAddedColumns(){
        f.ddl="CREATE TABLE `t` (`a` tinytext, b longblob, n int)";
        String sql="ALTER TABLE `db`.`t` DROP COLUMN A, MODIFY COLUMN n MEDIUMTEXT, ADD c BLOB;";
        var hit=f.sdk.reviewAlterLobCount(f.connection(),sql).getFirst();
        assertEquals("COL.007",hit.code());
        var e=hit.evidence().getFirst();
        assertEquals(3,e.value());assertEquals("`db`.`t`",sql.substring(e.span().start(),e.span().end()));
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`"),f.calls);assertEquals(2,f.closed);
    }
    @Test void upstreamConfiguredThresholdProjectsOnlyTheTwoSourceFixtures(){
        var limits=new advisor.core.ReviewLimits(java.util.Map.of(advisor.core.ReviewLimits.Limit.LOB_COLUMNS,1));
        f.definitions=java.util.Map.of("SHOW CREATE TABLE `t1`","CREATE TABLE t1 (id int, title text);",
                                      "SHOW CREATE TABLE `t2`","CREATE TABLE t2 (id int, title text);");
        var positive=f.sdk.reviewAlterLobCount(f.connection(),"alter table t1 add column other text;",limits);
        assertEquals("COL.007",positive.getFirst().code());
        assertTrue(f.sdk.reviewAlterLobCount(f.connection(),"alter table t2 add column col varchar(10);",limits).isEmpty());
        assertEquals(List.of("SHOW CREATE TABLE `t1`","SHOW CREATE TABLE `t2`"),f.calls);
    }
    @Test void exactlyTwoAfterDropDoesNotWarn(){
        f.ddl="CREATE TABLE t(a TEXT,b BLOB,c LONGTEXT)";
        assertTrue(f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t DROP COLUMN c").isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"SELECT * FROM t","ALTER TABLE t ADD c TEXT, RENAME TO u",
        "ALTER TABLE t ADD c TEXT; DROP TABLE t","ALTER TABLE t ADD c TEXT DEFAULT ?","ALTER TABLE t ADD c TEXT /*!80000 INVISIBLE */",
        "ALTER TABLE t ADD c text, DROP COLUMN C"})
    void unsupportedSyntaxNeverReachesJdbc(String sql){
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql));
        assertTrue(f.calls.isEmpty());
    }
    @Test void noPartialVerdictOnConflictOrMissingDefinition(){
        String sql="ALTER TABLE t ADD b TEXT";
        f.ddl="CREATE TABLE t(B int)";
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql));
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t DROP COLUMN x"));
        f.temporary=true;
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql));
        f.temporary=false;f.ddl=null;
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql));
        assertEquals(8,f.closed);
    }
}
