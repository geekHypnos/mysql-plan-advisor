package advisor.core;

import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class FixedComparisonOperandTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void pointsToActualOperandInReadAndWriteTrees(){
        for(var c:List.of(
                List.of("SELECT a FROM t WHERE b=2 AND a BETWEEN f(1) AND 2","f(1)"),
                List.of("SELECT a FROM t JOIN u ON f(t.id)=u.id","f(t.id)"),
                List.of("SELECT a FROM t ORDER BY (a)=b","(a)"),
                List.of("SELECT a FROM t HAVING SUM(a)>0","SUM(a)"),
                List.of("DELETE FROM t WHERE a NOT BETWEEN 1 AND f(2)","f(2)"),
                List.of("UPDATE t SET b=1 WHERE a/2=100","a/2"))){
            var q=c.getFirst();
            var hits=(q.startsWith("SELECT")?sdk.reviewSql(q,ReviewLimits.DEFAULT,true):
                    sdk.reviewMutationSql(q,DdlReviewPolicy.DEFAULT,ReviewLimits.DEFAULT,true))
                    .stream().filter(f->f.code().equals("FUN.001")).toList();
            assertEquals(1,hits.size(),q);
            var span=hits.getFirst().evidence().getFirst().span();
            assertEquals(c.getLast(),q.substring(span.start(),span.end()),q);
        }
    }
    @Test void fixedShapeIsNotANativeIndexClaim(){
        String q="SELECT a FROM t WHERE a BETWEEN 1 AND f(2)";
        assertFalse(sdk.reviewSql(q,ReviewLimits.DEFAULT,false).stream().anyMatch(f->f.code().equals("FUN.001")));
        for(String expr:List.of("a=f(2)","f(a) IS NULL","-1=a","a BETWEEN 1 AND 2"))
            assertFalse(sdk.reviewSql("SELECT a FROM t WHERE "+expr,ReviewLimits.DEFAULT,true)
                    .stream().anyMatch(f->f.code().equals("FUN.001")),expr);
    }
}
