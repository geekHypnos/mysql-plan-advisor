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
}
