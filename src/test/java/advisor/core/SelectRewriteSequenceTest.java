package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.core.SelectRewriteSequence.Rule.*;

class SelectRewriteSequenceTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void usesUpstreamOrderOnceAndEvidenceIsRelativeToEachStage(){
        String sql="SELECT k FROM t WHERE 1=1 HAVING k>?";
        var result=sdk.rewriteSelect(sql,Set.of(RM_PARENTHESIS,ALWAYS_TRUE,HAVING));
        assertEquals(List.of(HAVING,ALWAYS_TRUE,RM_PARENTHESIS),result.steps().stream().map(s->s.rule()).toList());
        String current=sql;
        for(var step:result.steps()){
            assertEquals(current,step.inputSql());
            var candidate=step.candidate().orElseThrow();
            assertEquals("PENDING_VALIDATION",candidate.status());
            for(var e:candidate.evidence())assertEquals(e.value(),current.substring(e.span().start(),e.span().end()));
            current=candidate.candidateSql();
        }
        assertEquals("SELECT k FROM t WHERE k>?",result.candidateSql().orElseThrow());
    }
    @Test void rejectedStepDoesNotAdvanceTextOrInvalidateOtherCandidates(){
        String sql="SELECT k FROM t WHERE ((k=?))";
        var result=sdk.rewriteSelect(sql,Set.of(HAVING,RM_PARENTHESIS));
        assertTrue(result.steps().getFirst().candidate().isEmpty());
        assertFalse(result.steps().getFirst().reason().isBlank());
        assertEquals(sql,result.steps().getLast().inputSql());
        assertEquals("SELECT k FROM t WHERE k=?",result.candidateSql().orElseThrow());
    }
    @Test void noImplicitCardinalityOrOrderingChange(){
        for(var sql:List.of("SELECT k FROM t UNION SELECT k FROM t","SELECT k FROM t GROUP BY k")){
            assertTrue(sdk.rewriteSelect(sql,Set.of(ALWAYS_TRUE,RM_PARENTHESIS)).candidateSql().isEmpty());
            assertTrue(sdk.rewriteSelect(sql,Set.of()).steps().isEmpty());
        }
        assertEquals("SELECT k FROM t UNION ALL SELECT k FROM t",sdk.rewriteSelect("SELECT k FROM t UNION SELECT k FROM t",
                Set.of(UNION_ALL_ACCEPT_DUPLICATES)).candidateSql().orElseThrow());
        assertEquals("SELECT k FROM t GROUP BY k ORDER BY NULL",sdk.rewriteSelect("SELECT k FROM t GROUP BY k",
                Set.of(ORDER_BY_NULL_ACCEPT_UNORDERED)).candidateSql().orElseThrow());
    }
    @Test void aLaterSkipDoesNotDiscardAcceptedSql(){
        var r=sdk.rewriteSelect("SELECT k FROM t HAVING k>?",Set.of(HAVING,ALWAYS_TRUE));
        assertTrue(r.steps().getLast().candidate().isEmpty());
        assertEquals("SELECT k FROM t WHERE k>?",r.candidateSql().orElseThrow());
    }
    @ParameterizedTest @ValueSource(strings={"DELETE FROM t","SELECT k FROM t; SELECT 2","SELECT /*+ hint */ k FROM t","SELECT /*!80000 DISTINCT */ k FROM t","SELECT ("})
    void rejectsInvalidEnvelopeEvenIfNoRuleSelected(String sql){
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteSelect(sql,Set.of()));
    }
}
