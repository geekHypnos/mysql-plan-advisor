package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.core.StatementRewriteSequence.Rule.*;
import static org.junit.jupiter.api.Assertions.*;

class StatementRewriteSequenceTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void readPreviewCanNeverBecomeAWriteReplacement(){
        String sql="UPDATE t SET v='🐱' WHERE 1=1 AND ((k=2))";
        var seq=sdk.rewriteStatement(sql,Set.of(TRUNCATE_ACCEPT_DDL,RM_PARENTHESIS,ALWAYS_TRUE,DML_TO_SELECT));
        assertEquals(List.of(DML_TO_SELECT,ALWAYS_TRUE,TRUNCATE_ACCEPT_DDL,RM_PARENTHESIS),seq.steps().stream().map(s->s.rule()).toList());
        String current=sql;
        for(var step:seq.steps()){
            assertEquals(current,step.inputSql());
            if(step.rule()==TRUNCATE_ACCEPT_DDL){assertTrue(step.candidate().isEmpty());assertFalse(step.reason().isBlank());continue;}
            var candidate=step.candidate().orElseThrow();
            assertEquals("ACCESS_PREVIEW_ONLY",candidate.status());
            for(var e:candidate.evidence())assertEquals(e.value(),current.substring(e.span().start(),e.span().end()));
            current=candidate.candidateSql();
        }
        var end=seq.outcome().orElseThrow();
        assertEquals("SELECT * FROM t WHERE k=2",end.sql());assertEquals("ACCESS_PREVIEW_ONLY",end.status());
        assertTrue(end.preconditions().stream().anyMatch(n->n.contains("写锁")));
    }
    @Test void createOptionsUseCurrentInputAndAccumulateContracts(){
        String sql="CREATE TABLE t(id BIGINT, v INT(3)) ENGINE=MyISAM AUTO_INCREMENT=999 COMMENT='🐱'";
        var r=sdk.rewriteStatement(sql,Set.of(INTEGER_WIDTH_ACCEPT_LEGACY,AUTO_INCREMENT_ACCEPT_RESET,ENGINE_ACCEPT_INNODB));
        assertEquals(List.of(ENGINE_ACCEPT_INNODB,AUTO_INCREMENT_ACCEPT_RESET,INTEGER_WIDTH_ACCEPT_LEGACY),r.steps().stream().map(s->s.rule()).toList());
        String input=sql;
        for(var step:r.steps()){
            assertEquals(input,step.inputSql());var c=step.candidate().orElseThrow();
            for(var e:c.evidence())assertEquals(e.value(),input.substring(e.span().start(),e.span().end()));
            input=c.candidateSql();
        }
        assertEquals("CREATE TABLE t(id BIGINT(20), v INT(10)) ENGINE=InnoDB AUTO_INCREMENT=1 COMMENT='🐱'",input);
        assertEquals("PENDING_VALIDATION",r.outcome().orElseThrow().status());
        assertEquals(3,r.outcome().orElseThrow().preconditions().size());
    }
    @Test void canTidyWritePredicateWithoutConvertingTheWriteToSelect(){
        var sql="UPDATE t SET v='🐱 WHERE 1=1' WHERE 1=1 AND ((k=2)) ORDER BY k";
        var seq=sdk.rewriteStatement(sql,Set.of(ALWAYS_TRUE,RM_PARENTHESIS));
        assertEquals("UPDATE t SET v='🐱 WHERE 1=1' WHERE k=2 ORDER BY k",seq.outcome().orElseThrow().sql());
        assertEquals("PENDING_VALIDATION",seq.outcome().orElseThrow().status());
        for(var step:seq.steps())for(var e:step.candidate().orElseThrow().evidence())
            assertEquals(e.value(),step.inputSql().substring(e.span().start(),e.span().end()));
        var d=sdk.rewriteStatement("DELETE FROM t WHERE((k=2 OR k=3) AND v=?)",Set.of(RM_PARENTHESIS));
        assertEquals("DELETE FROM t WHERE(k=2 OR k=3) AND v=?",d.outcome().orElseThrow().sql());
    }
    @ParameterizedTest @ValueSource(strings={"DELETE FROM t WHERE 1=1","UPDATE t SET k=2 WHERE 1=1 AND 3>2",
        "UPDATE t SET k=2 WHERE 1=1 AND k=3 LIMIT 1","DELETE a FROM a JOIN b ON a.k=b.k WHERE 1=1 AND a.k=3",
        "UPDATE t SET k=2 WHERE 1=1 AND unknown_func(k)=3"})
    void noUnfilteredLimitedMultiTableOrUnprovedWrite(String sql){
        assertTrue(sdk.rewriteStatement(sql,Set.of(ALWAYS_TRUE,RM_PARENTHESIS,TRUNCATE_ACCEPT_DDL)).outcome().isEmpty());
    }
    @Test void onlyExplicitContractsAllowDeleteToBecomeDdl(){
        String sql="DELETE FROM t ORDER BY id";
        assertTrue(sdk.rewriteStatement(sql,Set.of()).outcome().isEmpty());
        assertTrue(sdk.rewriteStatement(sql,Set.of(TRUNCATE_ACCEPT_DDL)).outcome().isEmpty());
        var r=sdk.rewriteStatement(sql,Set.of(DML_ORDER_ACCEPT_ORDER_INDEPENDENT,TRUNCATE_ACCEPT_DDL));
        assertEquals("TRUNCATE TABLE t",r.outcome().orElseThrow().sql().strip());
        assertTrue(r.outcome().orElseThrow().preconditions().stream().anyMatch(n->n.contains("触发器")));
        assertTrue(sdk.rewriteStatement(sql+" LIMIT 1",Set.of(DML_ORDER_ACCEPT_ORDER_INDEPENDENT,TRUNCATE_ACCEPT_DDL)).outcome().isEmpty());
        assertEquals("ACCESS_PREVIEW_ONLY",sdk.rewriteStatement("DELETE FROM t",Set.of(TRUNCATE_ACCEPT_DDL,DML_TO_SELECT))
                .outcome().orElseThrow().status());
    }
    @Test void failureDoesNotDiscardEarlierCandidateOrInventChange(){
        var r=sdk.rewriteStatement("CREATE TABLE t(id INT ZEROFILL) ENGINE=MyISAM",
                Set.of(ENGINE_ACCEPT_INNODB,AUTO_INCREMENT_ACCEPT_RESET,INTEGER_WIDTH_ACCEPT_LEGACY));
        assertTrue(r.steps().getLast().candidate().isEmpty());assertEquals("CREATE TABLE t(id INT ZEROFILL) ENGINE=InnoDB",r.outcome().orElseThrow().sql());
        assertTrue(sdk.rewriteStatement("SELECT id FROM t",Set.of(DML_TO_SELECT)).outcome().isEmpty());
        var v=sdk.rewriteStatement("INSERT INTO t VALUES (1)",Set.of(DML_TO_SELECT,INSERT_COLUMNS)).outcome().orElseThrow();
        assertEquals("SELECT 1 FROM DUAL",v.sql());assertTrue(v.preconditions().stream().anyMatch(n->n.contains("占位")));
    }
    @ParameterizedTest @ValueSource(strings={"ALTER TABLE t ADD x INT; ALTER TABLE t ADD y INT","DROP TABLE t","TRUNCATE TABLE t",
        "DELETE FROM t; SELECT 1","UPDATE /*+ hint */ t SET x=1","INSERT INTO t VALUES (1) /*! SELECT 2 */"})
    void rejectsUnsupportedEnvelopeWithoutRules(String sql){
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteStatement(sql,Set.of()));
    }
}
