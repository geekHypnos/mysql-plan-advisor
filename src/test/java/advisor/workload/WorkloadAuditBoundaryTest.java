package advisor.workload;
import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
class WorkloadAuditBoundaryTest {
    static WorkloadAnalyzer.Item audit(String q){
        var t=new PtDigestReader.Template("AB","normalized",1,BigDecimal.ONE,q,null,null);
        return new WorkloadAnalyzer().offline(WorkloadRanking.top(new PtDigestReader.Digest(List.of(t),null),1)).items().getFirst();
    }
    @Test void lexicalCrossStatementReviewHasActualSourcePositionNotRawSensitiveValue(){
        for(String q:List.of("SET @v=' secret '","EXPLAIN SELECT a FROM t WHERE a=' secret '","DO ' secret '")){
            var item=audit(q);
            var finding=item.findings().stream().filter(x->x.code().equals("ARG.009")).findFirst().orElseThrow();
            var span=finding.locations().getFirst().span(); assertEquals("' secret '",q.substring(span.start(),span.end()));
            assertFalse(item.toString().contains("secret"));assertEquals("OFFLINE_MODE",item.verification().reasonCode());
        }
        for(String q:List.of("SET @v='secret'","DO 1 /* ' secret ' */"))
            assertTrue(audit(q).findings().stream().noneMatch(x->x.code().equals("ARG.009")));
    }
    @Test void cutoffIncludingParseablePrefixCannotAuthorizeAQuery(){
        var item=audit("SELECT 1"+" ".repeat(9992));assertEquals("POSSIBLY_TRUNCATED",item.diagnosis().reasonCode());
        assertEquals(item.diagnosis(),item.rewrite());
    }
}
