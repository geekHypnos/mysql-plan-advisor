package advisor.mysql;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import advisor.core.*;
import static advisor.core.StatementRewriteSequence.Rule.*;
import static org.junit.jupiter.api.Assertions.*;

class StatementRewriteJdbcTest {
    final StarExpansionTest f=new StarExpansionTest();
    @ParameterizedTest @ValueSource(strings={"UPDATE t SET v=? WHERE id=2","DELETE FROM t WHERE id=?","INSERT INTO t SELECT ? FROM u","REPLACE INTO t VALUES (?)"})
    void neverLetsPreviewEraseAnUnboundParameter(String sql){
        assertThrows(UnboundParameterException.class,()->f.sdk.rewriteStatement(f.connection("id"),sql,Set.of(DML_TO_SELECT,INSERT_COLUMNS,STAR_TO_COLUMNS)));
        assertTrue(f.calls.isEmpty());
    }
    @Test void expansionAfterDeleteReadsOnlyMetadata(){
        var r=f.sdk.rewriteStatement(f.connection("id"),"DELETE FROM t WHERE ((id=2))",Set.of(RM_PARENTHESIS,STAR_TO_COLUMNS,DML_TO_SELECT));
        assertEquals("SELECT `t`.`id` FROM t WHERE id=2",r.outcome().orElseThrow().sql());
        assertEquals("ACCESS_PREVIEW_ONLY",r.outcome().orElseThrow().status());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT * FROM `t` LIMIT 0"),f.calls);
    }
    @Test void replaceCanNameTargetWithoutPreviewAndRetainsLiteralQuestionMark(){
        var sql="REPLACE INTO db.t VALUES ('?')";
        var r=f.sdk.rewriteStatement(f.connection("id"),sql,Set.of(INSERT_COLUMNS));
        assertEquals("REPLACE INTO db.t (`id`) VALUES ('?')",r.outcome().orElseThrow().sql());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`","SELECT * FROM `db`.`t` LIMIT 0"),f.calls);
    }
    @ParameterizedTest @ValueSource(strings={"INSERT","REPLACE"})
    void namedTargetConsumesExpandedUnionProjectionWithoutExecutingWrite(String verb){
        String sql=verb+" INTO dst SELECT a.* FROM src a UNION ALL SELECT b.* FROM src b";
        f.projections=Map.of("SELECT * FROM `src` LIMIT 0",new String[]{"v","id"},
                "SELECT * FROM `dst` LIMIT 0",new String[]{"payload","key_id"});
        var seq=f.sdk.rewriteStatement(f.connection(),sql,Set.of(INSERT_COLUMNS,STAR_TO_COLUMNS));
        assertEquals(List.of(STAR_TO_COLUMNS,INSERT_COLUMNS),seq.steps().stream().map(StatementRewriteSequence.Step::rule).toList());
        var expanded=seq.steps().getFirst().candidate().orElseThrow();
        assertEquals(List.of("a.*","b.*"),expanded.evidence().stream()
                .map(e->sql.substring(e.span().start(),e.span().end())).toList());
        String source="SELECT `a`.`v`, `a`.`id` FROM src a UNION ALL SELECT `b`.`v`, `b`.`id` FROM src b";
        assertEquals(verb+" INTO dst "+source,seq.steps().getLast().inputSql());
        assertEquals(verb+" INTO dst (`payload`, `key_id`) "+source,seq.outcome().orElseThrow().sql());
        assertEquals(List.of("SHOW CREATE TABLE `src`","SELECT * FROM `src` LIMIT 0",
                "SHOW CREATE TABLE `dst`","SELECT * FROM `dst` LIMIT 0"),f.calls);
    }
    @ParameterizedTest @ValueSource(strings={"INSERT","REPLACE"})
    void nullIsOneProjectionColumnNotAMissingSourceOrParameter(String verb)throws Exception{
        var q=verb+" INTO dst SELECT 1,20 UNION ALL SELECT 2,NULL";
        var local=f.sdk.prepareLocalRewriteMetadata(q,INSERT_COLUMNS).orElseThrow();
        var expected=q.replace("dst","dst (`id`, `v`)");
        assertEquals(expected,local.build(f.connection("id","v")).candidateSql());
        assertEquals(expected,f.sdk.nameInsertColumns(f.connection("id","v"),q).candidateSql());
        var mixed=verb+" INTO dst SELECT a.* FROM src a UNION ALL SELECT 3,NULL";
        var steps=f.sdk.prepareLocalWriteProjection(mixed,true).build(f.connection("id","v"));
        assertEquals(mixed.replace("dst","dst (`id`, `v`)").replace("a.*","`a`.`id`, `a`.`v`"),
                steps.getLast().candidate().orElseThrow().candidateSql());
        assertTrue(f.calls.stream().noneMatch(qs->qs.startsWith(verb)||qs.contains("UNION")));
    }
    @Test void noPartialCandidateForTemporaryTargetSourceOrUnprojectedJoin()throws Exception{
        String q="REPLACE INTO dst SELECT x.* FROM src x JOIN dim y ON x.id=y.id";
        var prepared=f.sdk.prepareLocalWriteProjection(q,true);
        for(String hidden:List.of("dst","src","dim")){
            f.calls.clear();f.shadowed="SHOW CREATE TABLE `"+hidden+"`";
            assertThrows(IllegalArgumentException.class,()->prepared.build(f.connection("id","v")));
            assertEquals(f.shadowed,f.calls.getLast());
            assertTrue(f.calls.stream().allMatch(cmd->cmd.startsWith("SHOW CREATE TABLE")));
        }
        f.calls.clear();f.shadowed=null;
        f.projections=Map.of("SELECT * FROM `src` LIMIT 0",new String[]{"x1","x2"},
                "SELECT * FROM `dst` LIMIT 0",new String[]{"id","v"});
        var versions=prepared.build(f.connection());
        assertEquals("REPLACE INTO dst (`id`, `v`) SELECT `x`.`x1`, `x`.`x2` FROM src x JOIN dim y ON x.id=y.id",
                versions.getLast().candidate().orElseThrow().candidateSql());
        assertEquals(5,f.calls.size());
    }
    @Test void temporaryTargetDoesNotAcquireAnInferredColumnListAfterSourceExpansion(){
        f.shadowed="SHOW CREATE TABLE `dst`";
        var seq=f.sdk.rewriteStatement(f.connection("id"),"INSERT INTO dst SELECT * FROM src",Set.of(STAR_TO_COLUMNS,INSERT_COLUMNS));
        assertTrue(seq.steps().getLast().candidate().isEmpty());
        assertFalse(seq.steps().getLast().reason().isBlank());
        assertEquals("INSERT INTO dst SELECT `src`.`id` FROM src",seq.outcome().orElseThrow().sql());
        assertEquals(List.of("SHOW CREATE TABLE `src`","SELECT * FROM `src` LIMIT 0",f.shadowed),f.calls);
    }
    @Test void afterConversionTargetLookupNeverRunsEvenIfExplicitlyRequested(){
        var r=f.sdk.rewriteStatement(f.connection("id"),"INSERT INTO dst SELECT id FROM src WHERE 1=1 AND id=2",
                Set.of(DML_TO_SELECT,INSERT_COLUMNS,ALWAYS_TRUE));
        assertTrue(r.steps().get(1).candidate().isEmpty());assertEquals("SELECT id FROM src WHERE id=2",r.outcome().orElseThrow().sql());
        assertTrue(f.calls.isEmpty());
    }
    @Test void countAfterExpansionUsesUpdatedOffsetsAndConfirmsSelfJoinOnlyOnce(){
        String q="SELECT x.*, COUNT(y.id) AS n FROM t x JOIN t y ON x.id=y.id GROUP BY x.id";
        f.nullability=java.sql.ResultSetMetaData.columnNoNulls;
        f.projections=Map.of("SELECT * FROM `t` LIMIT 0",new String[]{"id","v"});
        var steps=f.sdk.rewriteStatement(f.connection("id"),q,Set.of(COUNT_STAR,STAR_TO_COLUMNS)).steps();
        String expanded=q.replace("x.*","`x`.`id`, `x`.`v`");
        assertEquals(expanded,steps.getLast().inputSql());
        var count=steps.getLast().candidate().orElseThrow();
        assertEquals(expanded.replace("COUNT(y.id)","COUNT(*)"),count.candidateSql());
        assertEquals(expanded.indexOf("y.id"),count.evidence().getFirst().span().start());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT * FROM `t` LIMIT 0","SELECT `id` FROM `t` LIMIT 0"),f.calls);
    }
    @Test void distinctAfterExpansionUsesOriginalDictionaryAndVisibleKey(){
        f.ddl="CREATE TABLE t(id INT NOT NULL, v INT, PRIMARY KEY(id)) ENGINE=InnoDB";
        var q="SELECT DISTINCT x.* FROM t x";
        var steps=f.sdk.rewriteStatement(f.connection("v","id"),q,Set.of(DISTINCT_STAR,STAR_TO_COLUMNS)).steps();
        assertEquals("SELECT  `x`.`v`, `x`.`id` FROM t x",steps.getLast().candidate().orElseThrow().candidateSql());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT * FROM `t` LIMIT 0"),f.calls);
    }
    @Test void independentlyAdmittedSecondRuleRetainsOriginalCoordinates()throws Exception{
        String sql="SELECT COUNT(id) AS n FROM t";
        f.nullability=java.sql.ResultSetMetaData.columnNoNulls;
        var prepared=f.sdk.prepareLocalSelectProjection(sql,Set.of(STAR_TO_COLUMNS,COUNT_STAR));
        var steps=prepared.build(f.connection("id"));
        assertTrue(steps.getFirst().candidate().isEmpty());assertEquals(sql,steps.getLast().inputSql());
        assertEquals("SELECT COUNT(*) AS n FROM t",steps.getLast().candidate().orElseThrow().candidateSql());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SELECT `id` FROM `t` LIMIT 0"),f.calls);
        f.calls.clear();
        var expanded="SELECT DISTINCT `x`.`id`, `x`.`v` FROM t x";
        f.ddl="CREATE TABLE t(id INT NOT NULL,v INT,PRIMARY KEY(id)) ENGINE=InnoDB";
        var distinct=f.sdk.prepareLocalSelectProjection(expanded,Set.of(STAR_TO_COLUMNS,DISTINCT_STAR));
        var second=distinct.build(f.connection("id","v"));
        assertTrue(second.getFirst().candidate().isEmpty());
        assertEquals(expanded.replace("DISTINCT",""),second.getLast().candidate().orElseThrow().candidateSql());
        f.calls.clear();f.temporary=true;
        assertTrue(distinct.build(f.connection("id","v")).getLast().candidate().isEmpty());
        assertEquals(List.of("SHOW CREATE TABLE `t`"),f.calls);
    }
    @Test void projectionChainChecksUnprojectedTablesAndCachesNeitherFailuresNorOtherRequests()throws Exception{
        var q="SELECT x.*, COUNT(y.id) AS n FROM t x LEFT JOIN u y ON x.id=y.id GROUP BY x.id";
        var chain=f.sdk.prepareLocalSelectProjection(q,Set.of(COUNT_STAR,STAR_TO_COLUMNS));
        f.shadowed="SHOW CREATE TABLE `u`";
        assertThrows(IllegalArgumentException.class,()->chain.build(f.connection("id")));
        assertEquals(List.of("SHOW CREATE TABLE `t`",f.shadowed),f.calls);
        f.shadowed=null;f.calls.clear();
        var steps=chain.build(f.connection("id"));
        assertTrue(steps.getFirst().candidate().isPresent());assertTrue(steps.getLast().candidate().isEmpty());
        assertTrue(steps.getLast().reason().contains("外连接"));
        assertEquals(List.of("SHOW CREATE TABLE `t`","SHOW CREATE TABLE `u`","SELECT * FROM `t` LIMIT 0"),f.calls);
    }
    @Test void noMetadataGrantForPartialOrUnsafeProjectionChain(){
        for(String q:List.of("SELECT DISTINCT `x`.`id` FROM other.t x","SELECT DISTINCT x.* FROM t x WHERE x.id=?",
                "SELECT x.*,count(distinct x.id) FROM t x","SELECT x.*,count(x.id) FROM t x UNION ALL SELECT y.*,count(y.id) FROM bad.t y")){
            assertThrows(IllegalArgumentException.class,()->f.sdk.prepareLocalSelectProjection(q,Set.of(STAR_TO_COLUMNS,DISTINCT_STAR)),q);
        }
        assertThrows(IllegalArgumentException.class,()->f.sdk.prepareLocalSelectProjection("SELECT * FROM t",Set.of(STAR_TO_COLUMNS,TRUNCATE_ACCEPT_DDL)));
        assertTrue(f.calls.isEmpty());
    }
}
