package advisor.mysql;

import advisor.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class GroupAliasReviewTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final BorrowedConnectionTest.Fake f=new BorrowedConnectionTest.Fake();
    final String sql="SELECT FROM_UNIXTIME(x.col) AS period, COUNT(*) AS n FROM db.t x GROUP BY PeRiOd";
    @Test void provesAliasAndPointsToUseAndDefinitionWithoutExecutingSql(){
        f.tableDefinition="CREATE TABLE `t` (`col` BIGINT)";
        var r=sdk.reviewGroupByAliases(f.connection(),sql);
        assertEquals(List.of("CLA.010"),r.stream().map(Finding::code).toList());
        assertEquals(List.of("PeRiOd","FROM_UNIXTIME(x.col) AS period"),r.getFirst().evidence().stream().map(e->sql.substring(e.span().start(),e.span().end())).toList());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`"),f.queries);assertEquals(0,f.closed);
        assertFalse(sdk.reviewSql(sql).stream().anyMatch(h->h.code().equals("CLA.010")));
    }
    @ParameterizedTest @ValueSource(strings={"CREATE TABLE t(col BIGINT, PERIOD BIGINT)","CREATE TABLE t(col BIGINT, PERIOD INT /*!80023 INVISIBLE */)",
        "CREATE TABLE t(other BIGINT)","CREATE TEMPORARY TABLE t(col INT)","CREATE TABLE t (...)","CREATE VIEW t AS SELECT 1 AS col"})
    void noGuessFromInputCollisionOrIncompleteSource(String ddl){
        f.tableDefinition=ddl;assertTrue(sdk.reviewGroupByAliases(f.connection(),sql).isEmpty());assertEquals(1,f.queries.size());
    }
    @Test void reusesDefinitionForSelfJoinAndRequiresBoundExpressionInputs(){
        f.tableDefinition="CREATE TABLE t(id INT)";
        String sql="SELECT a.id-b.id AS delta, MOD(a.id,2) AS bucket FROM t a JOIN t b ON a.id=b.id GROUP BY bucket,delta";
        assertEquals(2,sdk.reviewGroupByAliases(f.connection(),sql).size());
        assertEquals(List.of("SHOW CREATE TABLE `t`"),f.queries);
        assertTrue(sdk.reviewGroupByAliases(f.connection(),sql.replace("a.id-b.id","id-b.id").replace("bucket,delta","delta")).isEmpty());
    }
    @Test void unionBranchesShareDdlNotAliasBindings(){
        f.tableDefinition="CREATE TABLE t(id INT, bucket INT)";
        String left="SELECT MOD(a.id,2) AS bucket FROM t a GROUP BY bucket";
        String right="SELECT MOD(a.id,3) AS parity FROM t a GROUP BY parity";
        String union=left+" UNION ALL "+right;
        var findings=sdk.reviewGroupByAliases(f.connection(),union);
        assertEquals(1,findings.size());
        var where=findings.getFirst().evidence().getFirst().span();
        assertEquals(union.lastIndexOf("parity"),where.start());
        assertEquals("parity",union.substring(where.start(),where.end()));
        assertEquals(List.of("SHOW CREATE TABLE `t`"),f.queries);
    }
    @Test void lastUnionOperandParameterRejectedBeforeAnyDefinitionRead(){
        String union=sql+" UNION ALL "+sql+" LIMIT ?";
        assertThrows(UnboundParameterException.class,()->sdk.reviewGroupByAliases(f.connection(),union));
        assertTrue(f.queries.isEmpty());
    }
    @Test void qualifiedBaseColumnCannotBecomeGroupAliasAndUnknownMetadataIsNotAbsence(){
        assertTrue(sdk.reviewGroupByAliases(f.connection(),sql.replace("BY PeRiOd","BY x.period")).isEmpty());
        assertTrue(f.queries.isEmpty());
        f.metadataFails=true;assertTrue(sdk.reviewGroupByAliases(f.connection(),sql).isEmpty());
    }
    @Test void upstreamSameNameOperandIsNotEvidenceOfGroupingByExpression(){
        f.tableDefinition="CREATE TABLE tbl(col INT,cola INT)";
        assertTrue(sdk.reviewGroupByAliases(f.connection(),"SELECT cola-col col FROM tbl GROUP BY col").isEmpty());
        f.tableDefinition="CREATE TABLE tbl(cola INT)";
        assertTrue(sdk.reviewGroupByAliases(f.connection(),"SELECT cola-col col FROM tbl GROUP BY col").isEmpty());
    }
    @Test void incompleteVersionedDdlAndPotentialHiddenGeneratedPrimaryKeyAreNotProof(){
        f.tableDefinition="CREATE TABLE t(id INT, /*!80000 k INT */ v INT)";
        assertTrue(sdk.reviewGroupByAliases(f.connection(),"SELECT MOD(id,2) k FROM t GROUP BY k").isEmpty());
        f.tableDefinition="CREATE TABLE t(id INT)";
        assertTrue(sdk.reviewGroupByAliases(f.connection(),"SELECT MOD(id,2) my_row_id FROM t GROUP BY my_row_id").isEmpty());
        assertEquals(1,f.queries.size());
    }
    @Test void mergedInputIsNotAProjectionButCanBeAnOperandOfOne(){
        f.tableDefinition="CREATE TABLE t(id INT)";
        assertEquals(1,sdk.reviewGroupByAliases(f.connection(),"SELECT MOD(id,2) k FROM t a JOIN t b USING(id) GROUP BY k").size());
        assertTrue(sdk.reviewGroupByAliases(f.connection(),"SELECT MOD(id,2) id FROM t a JOIN t b USING(id) GROUP BY id").isEmpty());
    }
    @Test void duplicateOutputNameSuppressesWithoutMetadata(){
        for(String items:List.of("YEAR(id) k,id AS k","YEAR(id) id,id","*, YEAR(id) k")){
            String key=items.equals("YEAR(id) id,id")?"id":"k";
            assertTrue(sdk.reviewGroupByAliases(f.connection(),"SELECT "+items+" FROM t GROUP BY "+key).isEmpty());
        }
        assertTrue(f.queries.isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"SELECT YEAR(id) k FROM t GROUP BY k LIMIT ?","SELECT YEAR(id) k FROM t GROUP BY k FOR UPDATE",
        "WITH t AS (SELECT 1 AS id) SELECT YEAR(id) k FROM t GROUP BY k","SELECT YEAR(id) k FROM t GROUP BY k;SELECT 1",
        "SELECT SUM(id) k FROM t GROUP BY k","SELECT /*+ x */ YEAR(id) k FROM t GROUP BY k"})
    void rejectsBeforeAnyJdbc(String invalid){
        assertThrows(IllegalArgumentException.class,()->sdk.reviewGroupByAliases(f.connection(),invalid));assertEquals(0,f.calls);
    }
    @Test void everyJoinedInputMustExcludeTheAliasEvenWhenOnlyOneFeedsTheExpression(){
        var fixture=new StarExpansionTest();
        String sql="SELECT MOD(a.id,2) AS k FROM t a JOIN u b ON a.id=b.id GROUP BY k";
        String t="SHOW CREATE TABLE `t`",u="SHOW CREATE TABLE `u`";
        for(String right:List.of("CREATE TABLE u(id INT, k INT)","CREATE TABLE u(id INT)","CREATE TEMPORARY TABLE u(id INT)")){
            fixture.definitions=Map.of(t,"CREATE TABLE t(id INT)",u,right);
            assertEquals(right.equals("CREATE TABLE u(id INT)")?1:0,sdk.reviewGroupByAliases(fixture.connection(),sql).size());
            assertEquals(List.of(t,u),fixture.calls);fixture.calls.clear();
        }
    }
    @Test void specializedMetadataGrammarDoesNotReachExplainOrRuntimeVerification(){
        assertThrows(IllegalArgumentException.class,()->sdk.explain(f.connection(),sql));
        assertThrows(IllegalArgumentException.class,()->sdk.explainAnalyze(()->{throw new AssertionError("database");},sql,VerifyOptions.DEFAULT));
        assertTrue(f.queries.isEmpty());
    }
    @Test void analyzeUsesAlreadyReadDdlNotAPartialDictionaryListing() throws Exception {
        f.expectedSql="SELECT YEAR(id) AS k FROM t GROUP BY k";
        for(boolean shadow:List.of(false,true)){
            f.tableDefinition="CREATE TABLE t(id DATE"+(shadow?", k INT":"")+")";
            var r=sdk.analyze(f.connection(),f.expectedSql,AnalyzeOptions.DEFAULT);
            assertEquals(!shadow,r.findings().stream().anyMatch(h->h.code().equals("CLA.010")));
            assertEquals(1,f.queries.stream().filter(q->q.startsWith("SHOW CREATE")).count());f.queries.clear();
        }
    }
}
