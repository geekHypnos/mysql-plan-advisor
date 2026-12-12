package advisor.core;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.util.*;

class IndexNameHistoryTest {
    @Test void checksNamesNotColumnSetsAndReleasesNamesOnlyAfterDrop(){
        var ddl=List.of("CREATE TABLE t(a INT,b INT,KEY ix(a))","CREATE INDEX iy ON t(a)",
            "DROP INDEX ix ON t","ALTER TABLE t ADD KEY ix(b)","ALTER TABLE t RENAME INDEX iy TO iz",
            "CREATE UNIQUE INDEX `IX` ON t(a)");
        var rows=IndexNameHistory.review(ddl);
        assertEquals(List.of("DECLARED_TABLE","INDEX_ADDED","INDEX_DROPPED","INDEX_ADDED","INDEX_RENAMED","DUPLICATE_INDEX_NAME"),
            rows.stream().map(IndexNameHistory.Step::reasonCode).toList());
        var last=rows.getLast();assertEquals("`IX`",ddl.getLast().substring(last.span().start(),last.span().end()));
    }
    @Test void duplicateInsideCreateUsesTheSecondDefinitionNotAQuotedComment(){
        String sql="CREATE TABLE t(a INT COMMENT 'KEY ix(a)',b INT, KEY ix(a), UNIQUE KEY `IX`(b))";
        var row=IndexNameHistory.review(List.of(sql)).getFirst();
        assertEquals("DUPLICATE_INDEX_NAME",row.reasonCode());assertEquals(sql.lastIndexOf("`IX`"),row.span().start());
        assertEquals("DECLARED_TABLE",IndexNameHistory.review(List.of("CREATE TABLE t(a INT, KEY x(a), KEY y(a))")).getFirst().reasonCode());
    }
    @Test void neverGuessesUnknownHistoryOrAppliesAnythingAfterConflict(){
        var result=IndexNameHistory.review(List.of("CREATE TABLE t(a INT,KEY ix(a))","ALTER TABLE t ADD KEY ix(a)","DROP INDEX ix ON t"));
        assertEquals("PRIOR_STEP_FAILED",result.getLast().reasonCode());
        var unknown=IndexNameHistory.review(List.of("CREATE INDEX ix ON t(a)","ALTER TABLE t ADD KEY ix(a)"));
        assertTrue(unknown.stream().noneMatch(s->s.reasonCode().equals("DUPLICATE_INDEX_NAME")));
        var caseOnly=IndexNameHistory.review(List.of("CREATE TABLE t(a INT,KEY ix(a))","ALTER TABLE t RENAME INDEX ix TO IX","DROP INDEX IX ON t"));
        assertEquals("RENAME_CASE_NOT_PROJECTED",caseOnly.get(1).reasonCode());assertEquals("HISTORY_NOT_CONFIRMED",caseOnly.getLast().reasonCode());
        var renamed=IndexNameHistory.review(List.of("CREATE TABLE t(a INT,KEY ix(a))","ALTER TABLE t RENAME TO u","ALTER TABLE t ADD KEY ix(a)"));
        assertEquals("HISTORY_NOT_CONFIRMED",renamed.getLast().reasonCode());
    }
}
