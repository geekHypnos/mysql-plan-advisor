package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CountStarTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final StarExpansionTest fixture=new StarExpansionTest();
    @Test void preservesContractAndOuterText() throws SQLException {
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        String sql="SELECT '🐱', COUNT(x.id) AS n FROM db.t x WHERE x.id>0 GROUP BY x.id";
        var r=sdk.rewriteCountStar(fixture.connection("id"),sql);
        assertEquals(sql.replace("COUNT(x.id)","COUNT(*)"),r.candidateSql());
        assertEquals("x.id",r.evidence().getFirst().value());
        assertEquals(java.util.List.of("SHOW CREATE TABLE `db`.`t`","SELECT `id` FROM `db`.`t` LIMIT 0"),fixture.calls);
        assertEquals(4,fixture.closed);
    }
    @Test void nullableKeyProvenBySameBlockAfterJoinFilter()throws SQLException{
        fixture.nullability=ResultSetMetaData.columnNullable;
        String sql="SELECT COUNT(r.id) n, COUNT(l.id) m FROM t l LEFT JOIN t r ON l.id=r.id "+
                "WHERE (r.id IS NOT NULL) AND (l.id=2 OR l.id=3)";
        var result=sdk.rewriteCountStar(fixture.connection("id"),sql);
        assertEquals(sql.replace("COUNT(r.id)","COUNT(*)"),result.candidateSql());
        assertEquals(List.of("r.id","r.id IS NOT NULL"),result.evidence().stream().map(Evidence::value).toList());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT `id` FROM `t` LIMIT 0"),fixture.calls);
    }
    @Test void unqualifiedSingleTableFilterIsBoundToTheSameCountColumn()throws SQLException{
        String sql="SELECT COUNT(x.id) n FROM t x WHERE id IS NOT NULL";
        fixture.nullability=ResultSetMetaData.columnNullableUnknown;
        assertEquals(sql.replace("COUNT(x.id)","COUNT(*)"),sdk.rewriteCountStar(fixture.connection("id"),sql).candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"WHERE l.id IS NOT NULL","WHERE r.id IS NULL",
            "WHERE r.id IS NOT NULL OR l.id=2","AND r.id IS NOT NULL"})
    void otherAliasOrOnOrDisjunctionCannotProveCount(String suffix){
        String sql="SELECT COUNT(r.id) n FROM t l LEFT JOIN t r ON l.id=r.id "+suffix;
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),sql));
        assertTrue(fixture.calls.isEmpty());
    }
    @Test void requiredFilterDoesNotLeakAcrossUnionOrAuthorizeTemporaryTables()throws SQLException{
        fixture.nullability=ResultSetMetaData.columnNullable;
        String a="SELECT COUNT(x.id) n FROM t x WHERE x.id IS NOT NULL";
        String b=" UNION ALL SELECT COUNT(x.id) n FROM t x";
        assertEquals(a.replace("COUNT(x.id)","COUNT(*)")+b,sdk.rewriteCountStar(fixture.connection("id"),a+b).candidateSql());
        fixture.temporary=true;fixture.calls.clear();
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),a));
        assertEquals(List.of("SHOW CREATE TABLE `t`"),fixture.calls);
    }
    @Test void refusesNullableAndUnknown(){
        for(var n:new int[]{ResultSetMetaData.columnNullable,ResultSetMetaData.columnNullableUnknown}){
            fixture.nullability=n;
            assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),"select count(id) as n from t"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"select COUNT (id) from t","select count(distinct id) n from t","select count(*) n from t",
        "select count(u.id) n from t","select count(u.id) n from t left join u on t.id=u.id",
        "select count(id) n from t where id=?","select count(id) n from (select id from u) t",
        "select count(id) n from t; select 1","select count(id),count(x. /*!80000 bogus */ id) m from t x","select count(id),count(id) m from t where id=?"})
    void refusesBeforeAnyJdbc(String sql){
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),sql));
        assertTrue(fixture.calls.isEmpty());
    }
    @Test void eachUnionArmHasIndependentNullExtensionAndOwner() throws SQLException {
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        String sql="SELECT COUNT(x.id) a,COUNT(y.id) b FROM l x LEFT JOIN r y ON x.id=y.id "+
                "UNION ALL SELECT COUNT(x.id) a,COUNT(y.id) b FROM r x RIGHT JOIN l y ON x.id=y.id";
        var result=sdk.rewriteCountStar(fixture.connection("id"),sql);
        assertEquals("SELECT COUNT(*) a,COUNT(y.id) b FROM l x LEFT JOIN r y ON x.id=y.id "+
                "UNION ALL SELECT COUNT(x.id) a,COUNT(*) b FROM r x RIGHT JOIN l y ON x.id=y.id",result.candidateSql());
        assertEquals(List.of("x.id","y.id"),result.evidence().stream().map(e->sql.substring(e.span().start(),e.span().end())).toList());
        assertEquals(List.of("SHOW CREATE TABLE `l`","SELECT `id` FROM `l` LIMIT 0"),fixture.calls);
    }
    @Test void commaPrefixNotNullExtendedByFollowingRightJoin() throws SQLException {
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        String sql="SELECT COUNT(db.t.id) n,COUNT(b.id) m FROM db.t,b RIGHT JOIN c ON b.id=c.id";
        assertEquals(sql.replace("COUNT(db.t.id)","COUNT(*)"),sdk.rewriteCountStar(fixture.connection("id"),sql).candidateSql());
    }
    @Test void laterUnionGuardRefusalOpensNoStatement(){
        String sql="SELECT COUNT(id) FROM a UNION ALL SELECT COUNT(id) FROM b WHERE id=?";
        assertThrows(UnboundParameterException.class,()->sdk.rewriteCountStar(fixture.connection("id"),sql));
        assertTrue(fixture.calls.isEmpty());
    }
    @Test void preservesUnaliasedServerLabelAndReusesTheSameColumnProof() throws SQLException {
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        String probe="SELECT cOuNt( x.id ) FROM `db`.`t` AS `x` WHERE 0 LIMIT 0";
        fixture.projections=Map.of(probe,new String[]{"cOuNt( x.id )"});
        String sql="SELECT '🐱', cOuNt( x.id ), COUNT(x.ID) AS n FROM db.t x WHERE ((x.id>0));";
        var seq=sdk.rewriteSelect(fixture.connection("id"),sql,Set.of(SelectRewriteSequence.Rule.COUNT_STAR,SelectRewriteSequence.Rule.RM_PARENTHESIS));
        var r=seq.steps().getFirst().candidate().orElseThrow();
        assertEquals(List.of("x.id","x.ID"),r.evidence().stream().map(e->sql.substring(e.span().start(),e.span().end())).toList());
        assertEquals("SELECT '🐱', cOuNt( * ) AS 'cOuNt( x.id )', COUNT(*) AS n FROM db.t x WHERE x.id>0;",seq.candidateSql().orElseThrow());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`","SELECT `id` FROM `db`.`t` LIMIT 0",probe),fixture.calls);
        assertEquals(6,fixture.closed);
    }
    @Test void independentlyProvesCountsAndLeavesNullableAndExistingStarsIntact() throws SQLException {
        fixture.columnNullability=Map.of("id",ResultSetMetaData.columnNoNulls,"other",ResultSetMetaData.columnNullable);
        var sql="SELECT COUNT(id) n,COUNT(other),COUNT(*) all_rows FROM t";
        var r=sdk.rewriteCountStar(fixture.connection("id","other"),sql);
        assertEquals(sql.replace("COUNT(id)","COUNT(*)"),r.candidateSql());
        assertEquals(1,r.evidence().size());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT `id`, `other` FROM `t` LIMIT 0"),fixture.calls);
    }
    @Test void preservesDuplicateAnonymousLabelsInProjectionOrder() throws SQLException {
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        String probe="SELECT count(id), count(id) FROM `t` WHERE 0 LIMIT 0";
        fixture.projections=Map.of(probe,new String[]{"count(id)","count(id)"});
        var r=sdk.rewriteCountStar(fixture.connection("id"),"SELECT count(id),count(id) FROM t");
        assertEquals("SELECT count(*) AS 'count(id)',count(*) AS 'count(id)' FROM t",r.candidateSql());
        assertEquals(3,fixture.calls.size());
    }
    @Test void anonymousLabelMustIdentifyTheMatchedExpressionAndFitAMysqlAlias(){
        String probe="SELECT count(id) FROM `t` WHERE 0 LIMIT 0";
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        for(String bad:List.of("count(other)","count(id)'", "count("+" ".repeat(256)+"id)")){
            fixture.projections=Map.of(probe,new String[]{bad});
            assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),"SELECT count(id) FROM t"));
        }
    }
    @Test void applicationSelectAndCandidateAreNotAllowedThroughOnlineExecution(){
        for(String sql:List.of("SELECT count(id) FROM t","SELECT count(*) AS 'count(id)' FROM t")){
            assertThrows(IllegalArgumentException.class,()->sdk.explain(fixture.connection(),sql));
            assertThrows(IllegalArgumentException.class,()->sdk.explainAnalyze(()->{throw new AssertionError("database");},sql,VerifyOptions.DEFAULT));
        }
        assertTrue(fixture.calls.isEmpty());
    }
    @Test void probeMetadataMismatchIsNotProofAndNoLabelProbeRuns(){
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("v","id"),"SELECT COUNT(id),COUNT(v) FROM t"));
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT `id`, `v` FROM `t` LIMIT 0"),fixture.calls);
    }
    @Test void tempShadow(){fixture.temporary=true;
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),"select count(id) n from t"));
        assertEquals(1,fixture.calls.size());
    }
    @Test void localCountConfirmsEvenUncountedTablesAndSharesMetadataAcrossUnionBranches()throws Exception{
        String sql="SELECT COUNT(l.id) AS n,COUNT(r.id) AS m FROM t l LEFT JOIN u r ON l.id=r.id "+
                "UNION ALL SELECT id,id FROM v";
        var prepared=sdk.prepareLocalRewriteMetadata(sql,StatementRewriteSequence.Rule.COUNT_STAR).orElseThrow();
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        for(String table:List.of("u","v")){
            fixture.calls.clear();fixture.shadowed="SHOW CREATE TABLE `"+table+"`";
            assertThrows(IllegalArgumentException.class,()->prepared.build(fixture.connection("id")));
            assertTrue(fixture.calls.contains(fixture.shadowed));
            assertFalse(fixture.calls.stream().anyMatch(q->q.startsWith("SELECT")));
        }
        fixture.calls.clear();fixture.shadowed=null;
        var candidate=prepared.build(fixture.connection("id"));
        assertEquals(sql.replace("COUNT(l.id)","COUNT(*)"),candidate.candidateSql());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SHOW CREATE TABLE `u`","SHOW CREATE TABLE `v`",
                "SELECT `id` FROM `t` LIMIT 0"),fixture.calls);
    }
    @Test void localCountProofDoesNotCrossUnionEvenWhenTheTableAndAliasRepeat()throws Exception{
        String first="SELECT COUNT(x.id) n FROM t x WHERE x.id IS NOT NULL";
        String second="SELECT COUNT(x.id) n FROM t x WHERE x.id IS NULL";
        var prepared=sdk.prepareLocalRewriteMetadata(first+" UNION ALL "+second,StatementRewriteSequence.Rule.COUNT_STAR).orElseThrow();
        fixture.nullability=ResultSetMetaData.columnNullable;
        var result=prepared.build(fixture.connection("id"));
        assertEquals(first.replace("COUNT(x.id)","COUNT(*)")+" UNION ALL "+second,result.candidateSql());
        assertEquals(List.of("x.id","x.id IS NOT NULL"),result.evidence().stream().map(Evidence::value).toList());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT `id` FROM `t` LIMIT 0"),fixture.calls);
    }
    private static final String HOURLY="SELECT HOUR(tm) AS h, COUNT(id) AS n FROM t GROUP BY HOUR(tm)";
    private static final String HAVING="SELECT name FROM t JOIN u ON t.k=u.k GROUP BY name HAVING COUNT(id)>1";
    @Test void groupedCountPreservesLabelAndFilter()throws SQLException{
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        fixture.definitions=Map.of("SHOW CREATE TABLE `t`","CREATE TABLE t(id INT NOT NULL,k INT,tm TIME)",
                "SHOW CREATE TABLE `u`","CREATE TABLE u(k INT,name VARCHAR(8))");
        for(var q:List.of(HOURLY,HAVING)){
            var c=sdk.rewriteCountStar(fixture.connection("id"),q);
            assertEquals(q.replace("COUNT(id)","COUNT(*)"),c.candidateSql());
        }
        assertTrue(fixture.calls.stream().noneMatch(s->s.contains("GROUP BY")));
    }
    @Test void groupedCountNeedsUniqueNonNullOwner(){
        fixture.ddl="CREATE TABLE t(id INT,k INT,tm TIME)";
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),HOURLY));
        fixture.nullability=ResultSetMetaData.columnNoNulls;
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),HAVING));
        fixture.temporary=true;
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),HOURLY));
    }
    @Test void unsafeGroupedShapesStopBeforeJdbc(){
        for(var q:List.of(HOURLY+" LIMIT 1",HOURLY.replace("tm) AS","k) AS"),HOURLY.replace("COUNT(","COUNT(DISTINCT "),
                HAVING.replace(" JOIN "," LEFT JOIN "),HAVING.replace(">1",">?"),HAVING+" OR 1=1",
                HAVING.replace("COUNT(","COUNT ("),HAVING.replace("JOIN u","JOIN db.u"))){
            assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(fixture.connection("id"),q),q);
        }
        assertTrue(fixture.calls.isEmpty());
    }
}
