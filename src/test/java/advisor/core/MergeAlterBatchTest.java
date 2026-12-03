package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class MergeAlterBatchTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void preservesFullColumnDefinitionsAndSourceOrdering(){
        String sql="ALTER TABLE app.t MODIFY old_n BIGINT UNSIGNED DEFAULT 1 COMMENT '🐱; DEFAULT, )', DROP COLUMN gone;\n"+
                "ALTER TABLE `app`.`t` CHANGE b renamed INT NOT NULL; ALTER TABLE app.t RENAME COLUMN c TO d;";
        var c=sdk.mergeAlter(sql);
        assertEquals("ALTER TABLE app.t MODIFY old_n BIGINT UNSIGNED DEFAULT 1 COMMENT '🐱; DEFAULT, )', DROP COLUMN gone, CHANGE b renamed INT NOT NULL, RENAME COLUMN c TO d;",c.candidateSql());
        assertEquals(4,c.evidence().size());
        for(var e:c.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
    }
    @Test void normalizesIndexStatementsWithoutDroppingUniquePrefixOrDirection(){
        var sql="CREATE UNIQUE INDEX ix ON `t` (name(10) DESC, id ASC); DROP INDEX ix_old ON t;"+
                "ALTER TABLE t RENAME KEY ix_other TO ix_new";
        var c=sdk.mergeAlter(sql);
        assertEquals("ALTER TABLE `t` ADD UNIQUE INDEX ix (name(10) DESC, id ASC), DROP INDEX ix_old, RENAME KEY ix_other TO ix_new;",c.candidateSql());
        assertEquals(List.of("CREATE UNIQUE INDEX ix ON `t` (name(10) DESC, id ASC)","DROP INDEX ix_old ON t","RENAME KEY ix_other TO ix_new"),
                c.evidence().stream().map(Evidence::value).toList());
    }
    @Test void identicalAlgorithmAndLockAreKeptOnceWithoutWeakeningAnyStatement(){
        String sql="CREATE INDEX ix ON db.t (k DESC) ALGORITHM=INPLACE LOCK=NONE; "+
                "ALTER TABLE db.t LOCK NONE, ADD x INT, ALGORITHM INPLACE; "+
                "DROP INDEX old_ix ON db.t LOCK=NONE ALGORITHM=INPLACE";
        var r=sdk.mergeAlter(sql);
        assertEquals("ALTER TABLE db.t ADD INDEX ix (k DESC), ADD x INT, DROP INDEX old_ix, ALGORITHM=INPLACE, LOCK=NONE;",r.candidateSql());
        assertTrue(r.evidence().stream().anyMatch(e->"LOCK NONE".equals(e.value())));
        for(var e:r.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
    }
    @ParameterizedTest @ValueSource(strings={
        "ALTER TABLE t ADD x INT, LOCK=NONE; ALTER TABLE t ADD y INT, LOCK=SHARED",
        "ALTER TABLE t ADD x INT, ALGORITHM=INPLACE; CREATE INDEX ix ON t(a) LOCK=NONE",
        "ALTER TABLE t ADD x INT, LOCK=DEFAULT, LOCK=DEFAULT; ALTER TABLE t ADD y INT, LOCK=DEFAULT",
        "ALTER TABLE t ADD x INT, ALGORITHM=INSTANT, LOCK=NONE; ALTER TABLE t ADD y INT, ALGORITHM=INSTANT, LOCK=NONE",
        "ALTER TABLE t ADD x INT, LOCK=NONE, ALGORITHM=COPY; ALTER TABLE t ADD y INT, LOCK=NONE, ALGORITHM=COPY",
        "ALTER TABLE t LOCK=NONE; ALTER TABLE t ADD y INT, LOCK=NONE"})
    void neverMergesConflictingOrIncompleteOnlineDdlOptions(String sql){
        assertThrows(IllegalArgumentException.class,()->sdk.mergeAlter(sql));
    }
    @Test void groupsIndependentTablesOnlyWithExplicitPermission(){
        String a="ALTER TABLE db.a ADD x INT",b="CREATE INDEX ix ON db.b (name(8))",c="ALTER TABLE db.a ADD y DATE";
        var batch=a+";"+b+";"+c+";";
        assertThrows(IllegalArgumentException.class,()->sdk.mergeAlter(batch));
        assertThrows(IllegalArgumentException.class,()->sdk.mergeAlterByTable(batch,false));
        var groups=sdk.mergeAlterByTable(batch,true);
        assertEquals(List.of("ALTER TABLE db.a ADD x INT, ADD y DATE;","ALTER TABLE db.b ADD INDEX ix (name(8));"),
                groups.stream().map(AlterMergeCandidate::candidateSql).toList());
        assertEquals(List.of("ADD x INT","ADD y DATE"),groups.getFirst().evidence().stream().map(Evidence::value).toList());
        assertThrows(IllegalArgumentException.class,()->sdk.mergeAlterByTable(batch+"DROP DATABASE db",true));
    }
    @Test void doesNotSwallowNumericDefaultsOrQuotedDelimiterText(){
        var r=sdk.mergeAlter("ALTER TABLE t ADD `odd` DECIMAL(9,2) NOT NULL DEFAULT -1.25 COMMENT 'a,b;it''s OK';"+
                "ALTER TABLE t ADD PRIMARY KEY (id), ADD UNIQUE KEY ix (ref DESC)");
        assertTrue(r.candidateSql().contains("DEFAULT -1.25 COMMENT 'a,b;it''s OK', ADD PRIMARY KEY (id), ADD UNIQUE KEY ix (ref DESC)"));
        assertEquals(3,r.evidence().size());
    }
    @Test void compactQuotedHeaderAndValidDropIndexSpelling(){
        var r=sdk.mergeAlter("alter table`t3`add index `idx_a`(a);alter table `t3`drop index`idx_b`");
        assertEquals("ALTER TABLE `t3` add index `idx_a`(a), drop index`idx_b`;",r.candidateSql());
    }
    @Test void qualifiedTableIdentityAndIndependentColumnOrder(){
        String sql="ALTER TABLE one.t ADD a INT AFTER base; ALTER TABLE two.t DROP COLUMN b";
        assertEquals(2,sdk.mergeAlterByTable(sql,true).size());
        var r=sdk.mergeAlter("ALTER TABLE t ADD a INT FIRST; ALTER TABLE t ADD b VARCHAR(25) DEFAULT 'x;z'");
        assertTrue(r.candidateSql().contains("FIRST, ADD b VARCHAR(25) DEFAULT 'x;z'"));
    }
    @ParameterizedTest @ValueSource(strings={
        "ALTER TABLE t ADD x INT; CREATE INDEX ix ON t(x)",
        "ALTER TABLE t DROP COLUMN x; ALTER TABLE t ADD COLUMN X int",
        "ALTER TABLE t ADD y INT AFTER x; ALTER TABLE t RENAME COLUMN x TO z",
        "ALTER TABLE t MODIFY x INT; ALTER TABLE t CHANGE y x INT",
        "ALTER TABLE t ADD INDEX ix(a); ALTER TABLE t ADD UNIQUE INDEX IX(b)",
        "ALTER TABLE t RENAME INDEX a TO b; DROP INDEX b ON t",
        "ALTER TABLE t DROP INDEX ix(b); ALTER TABLE t ADD y INT",
        "ALTER TABLE t ADD x INT; CREATE INDEX ix ON t ((LOWER(a)))",
        "CREATE INDEX ix ON t (name(0)); ALTER TABLE t ADD y INT",
        "CREATE INDEX ix ON t (a) ALGORITHM=INPLACE; ALTER TABLE t ADD y INT",
        "ALTER TABLE t ADD x INT; ALTER TABLE t ADD y INT /*!80000 NOT NULL */",
        "ALTER TABLE t ADD x INT; /* dropped statement? */ ALTER TABLE t ADD y INT",
        "ALTER TABLE t ADD x INT; ALTER TABLE T ADD y INT",
        "ALTER TABLE db.t ADD x INT; ALTER TABLE t ADD y INT",
        "ALTER TABLE t ADD x INT; ALTER TABLE t RENAME TO u",
        "ALTER TABLE t ADD x INT;;ALTER TABLE t ADD y INT",
        "ALTER TABLE t ADD x INT; ALTER TABLE t ADD y TEXT DEFAULT 'truncated",
        "ALTER TABLE t ADD x INT; ALTER TABLE t ADD `unterminated INT",
        "ALTER TABLE t ADD x INT FIRST; ALTER TABLE t ADD y INT FIRST",
        "ALTER TABLE t ADD x INT AFTER z; ALTER TABLE t ADD y INT AFTER Z",
        "ALTER TABLE t DROP COLUMN x; DROP INDEX ix_old ON t",
        "ALTER TABLE t RENAME INDEX ix_old TO ix_new; ALTER TABLE t DROP COLUMN x"})
    void failsWholeBatchOnDependencyAmbiguityOrUnknownSql(String sql){
        assertThrows(IllegalArgumentException.class,()->sdk.mergeAlterByTable(sql,true));
    }
}
