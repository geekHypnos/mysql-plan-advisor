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
}
