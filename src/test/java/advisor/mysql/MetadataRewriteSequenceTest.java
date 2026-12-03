package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.core.SelectRewriteSequence.Rule.*;
import static org.junit.jupiter.api.Assertions.*;

class MetadataRewriteSequenceTest {
    final StarExpansionTest f=new StarExpansionTest();
    @Test void distinctProofCanEnableNextOfflineRule(){
        f.ddl="CREATE TABLE t (id int, PRIMARY KEY(id)) ENGINE=InnoDB";
        String sql="SELECT DISTINCT * FROM t WHERE ((id=1))";
        var r=f.sdk.rewriteSelect(f.connection("id"),sql,Set.of(RM_PARENTHESIS,DISTINCT_STAR));
        assertEquals(List.of(DISTINCT_STAR,RM_PARENTHESIS),r.steps().stream().map(s->s.rule()).toList());
        assertEquals("SELECT  * FROM t WHERE id=1",r.candidateSql().orElseThrow());
        assertEquals("((id=1))",r.steps().getLast().candidate().orElseThrow().evidence().getFirst().value());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT * FROM `t` LIMIT 0"),f.calls);
    }
    @Test void havingCanEnableOrToInWithoutExplainOrIndexes(){
        var fake=new BorrowedConnectionTest.Fake();
        String sql="SELECT id FROM t HAVING id=1 OR id=2";
        var r=f.sdk.rewriteSelect(fake.connection(),sql,Set.of(OR_TO_IN,HAVING));
        assertEquals("SELECT id FROM t WHERE id IN (1, 2)",r.candidateSql().orElseThrow());
        assertEquals(List.of(HAVING,OR_TO_IN),r.steps().stream().map(s->s.rule()).toList());
        assertEquals(2,fake.queries.size());
        assertTrue(fake.queries.get(0).startsWith("SHOW CREATE TABLE"));
        assertTrue(fake.queries.get(1).contains("information_schema.columns"));
        assertEquals(0,fake.closed);
    }
    @Test void offlineNeverInfersMetadataAndKeepsIndependentSteps(){
        var r=f.sdk.rewriteSelect("SELECT * FROM t WHERE ((id=?))",Set.of(STAR_TO_COLUMNS,RM_PARENTHESIS));
        assertTrue(r.steps().getFirst().reason().contains("元数据"));
        assertEquals("SELECT * FROM t WHERE id=?",r.candidateSql().orElseThrow());
    }
    @ParameterizedTest @ValueSource(strings={"SELECT * FROM t WHERE id=?","SELECT DISTINCT * FROM t WHERE id=?",
        "SELECT id FROM t WHERE ?=1","SELECT /*+ hint */ * FROM t","SELECT * FROM t; DELETE FROM t","REPLACE INTO t VALUES (1)",
        "SELECT `t`.`id` FROM t WHERE ((id>0)) INTO OUTFILE 'no'"})
    void invalidInputMakesNoRequests(String sql){
        assertThrows(IllegalArgumentException.class,()->f.sdk.rewriteSelect(f.connection("id"),sql,EnumSet.allOf(SelectRewriteSequence.Rule.class)));
        assertTrue(f.calls.isEmpty());
    }
    @Test void literalQuestionMarkIsNotAParameter(){
        var r=f.sdk.rewriteSelect(f.connection("id"),"SELECT *, '?' FROM t",Set.of(STAR_TO_COLUMNS));
        assertEquals("SELECT `t`.`id`, '?' FROM t",r.candidateSql().orElseThrow());
    }
    @Test void expandedQuotedProjectionSurvivesTwoLaterRules(){
        String sql="SELECT * FROM db.t WHERE 1=1 AND ((id=3))";
        var r=f.sdk.rewriteSelect(f.connection("order","id"),sql,Set.of(STAR_TO_COLUMNS,ALWAYS_TRUE,RM_PARENTHESIS));
        assertEquals("SELECT `db`.`t`.`order`, `db`.`t`.`id` FROM db.t WHERE id=3",r.candidateSql().orElseThrow());
        assertTrue(r.steps().stream().allMatch(s->s.candidate().isPresent()));
        assertEquals(2,f.calls.size());
    }
    @Test void rewrittenCountCanParticipateInLaterCleanup(){
        f.nullability=ResultSetMetaData.columnNoNulls;
        var r=f.sdk.rewriteSelect(f.connection("id"),"SELECT COUNT(id) n FROM t WHERE (id>0)",Set.of(COUNT_STAR,RM_PARENTHESIS));
        assertEquals("SELECT COUNT(*) n FROM t WHERE id>0",r.candidateSql().orElseThrow());
    }
    @Test void partialCountRewriteStillComposesWithoutFalselyCountingNullableRows(){
        f.columnNullability=Map.of("id",java.sql.ResultSetMetaData.columnNoNulls,"v",java.sql.ResultSetMetaData.columnNullable);
        String sql="SELECT COUNT(id) n,COUNT(v),COUNT(*) FROM t WHERE ((id>0))";
        var seq=f.sdk.rewriteSelect(f.connection("id","v"),sql,Set.of(COUNT_STAR,RM_PARENTHESIS));
        assertEquals("SELECT COUNT(*) n,COUNT(v),COUNT(*) FROM t WHERE id>0",seq.candidateSql().orElseThrow());
        assertTrue(seq.steps().stream().allMatch(s->s.candidate().isPresent()));
        assertEquals(2,f.calls.size());
    }
    @Test void metadataOrCanFollowAnExplicitStarProjectionWithoutWideningExecution(){
        var fake=new BorrowedConnectionTest.Fake();
        String sql="SELECT `t`.`id` FROM t WHERE id=1 OR id=2";
        var r=f.sdk.rewriteSelect(fake.connection(),sql,Set.of(OR_TO_IN));
        assertEquals(sql.replace("id=1 OR id=2","id IN (1, 2)"),r.candidateSql().orElseThrow());
        assertThrows(IllegalArgumentException.class,()->f.sdk.explain(f.connection(),sql));
        assertTrue(f.calls.isEmpty());
    }
    @Test void shadowingDoesNotProduceDistinctCandidate(){
        f.temporary=true;
        var r=f.sdk.rewriteSelect(f.connection("id"),"SELECT DISTINCT * FROM t",Set.of(DISTINCT_STAR));
        assertTrue(r.candidateSql().isEmpty());
        assertFalse(r.steps().getFirst().reason().isBlank());
        assertEquals(List.of("SHOW CREATE TABLE `t`"),f.calls);
    }
    @Test void failedMetadataReadPreservesPreviousStageAndHidesDriverText(){
        f.denyQuery="SELECT `id` FROM `t` LIMIT 0";
        // A valid grouping rewrite precedes COUNT_STAR in the upstream order.
        String sql="SELECT COUNT(id) AS n FROM t GROUP BY id";
        var r=f.sdk.rewriteSelect(f.connection("id"),sql,Set.of(ORDER_BY_NULL_ACCEPT_UNORDERED,COUNT_STAR));
        assertEquals(sql+" ORDER BY NULL",r.candidateSql().orElseThrow());
        assertTrue(r.steps().getLast().candidate().isEmpty());
        assertTrue(r.steps().getLast().reason().contains("元数据"));
        assertFalse(r.steps().getLast().reason().contains("sensitive"));
        assertEquals(List.of("SHOW CREATE TABLE `t`",f.denyQuery),f.calls);
        f.denyQuery=null;f.nullability=ResultSetMetaData.columnNoNulls;
        assertEquals("SELECT COUNT(*) AS n FROM t GROUP BY id ORDER BY NULL",f.sdk.rewriteSelect(
            f.connection("id"),sql,Set.of(ORDER_BY_NULL_ACCEPT_UNORDERED,COUNT_STAR)).candidateSql().orElseThrow());
    }
    @ParameterizedTest @ValueSource(strings={
        "SELECT COUNT(DISTINCT id) n FROM t WHERE ((id>0))","SELECT COUNT(*) OVER () n FROM t WHERE ((id>0))",
        "SELECT `t`.`id` FROM t WHERE ((id>0)) FOR UPDATE"})
    void extendedProjectionIsNotABypass(String sql){
        assertTrue(f.sdk.rewriteSelect(f.connection(),sql,Set.of(RM_PARENTHESIS)).candidateSql().isEmpty());
        assertTrue(f.calls.isEmpty());
    }
    @Test void invokesCountAndMembershipProvers(){
        f.nullability=ResultSetMetaData.columnNoNulls;
        assertEquals("SELECT COUNT(*) AS n FROM t",f.sdk.rewriteSelect(f.connection("id"),
                "SELECT COUNT(id) AS n FROM t",Set.of(COUNT_STAR)).candidateSql().orElseThrow());
        f.ddl="CREATE TABLE t(id INT,PRIMARY KEY(id)) ENGINE=InnoDB";
        var result=f.sdk.rewriteSelect(f.connection("id"),"SELECT a.id FROM t a WHERE a.id IN (SELECT b.id FROM t b)",Set.of(SUB_TO_JOIN));
        assertTrue(result.candidateSql().orElseThrow().contains("INNER JOIN"));
    }
    @Test void appliesBothIndependentOrRegionsAgainstOriginalOffsets(){
        var fake=new BorrowedConnectionTest.Fake();
        String sql="SELECT '🐱', id FROM t WHERE (id=3 OR id IN (1,2)) AND (id=4 OR id=5)";
        var step=f.sdk.rewriteSelect(fake.connection(),sql,Set.of(OR_TO_IN)).steps().getFirst().candidate().orElseThrow();
        assertEquals("SELECT '🐱', id FROM t WHERE (id IN (3, 1, 2)) AND (id IN (4, 5))",step.candidateSql());
        assertEquals(List.of("id=3 OR id IN (1,2)","id=4 OR id=5"),step.evidence().stream().map(e->
            sql.substring(e.span().start(),e.span().end())).toList());
        assertEquals(2,fake.queries.size());
    }
    @Test void nullListItemsKeepTheirPositionsAndDoNotMaskAMismatchedLiteral(){
        var fake=new BorrowedConnectionTest.Fake();
        String base="SELECT id FROM t WHERE ";
        var rules=Set.of(OR_TO_IN);
        var good=f.sdk.rewriteSelect(fake.connection(),base+"id IN (NULL,2) OR id=3 OR id IN (NULL)",rules);
        assertEquals(base+"id IN (NULL, 2, 3, NULL)",good.candidateSql().orElseThrow());
        for(String rhs:List.of("id IN (NULL,'2') OR id=3","id IS NULL OR id=3","id NOT IN (NULL,2) OR id=3"))
            assertTrue(f.sdk.rewriteSelect(fake.connection(),base+rhs,rules).candidateSql().isEmpty());
    }
    @Test void nonMembershipFilterNeedsNoOrMetadata(){
        assertTrue(f.sdk.rewriteSelect(f.connection("id"),"SELECT id FROM t WHERE id=1",
                Set.of(OR_TO_IN)).candidateSql().isEmpty());
        assertTrue(f.calls.isEmpty());
    }
}
