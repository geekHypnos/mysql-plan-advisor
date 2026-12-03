package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class ChainedComparisonTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    List<Finding> review(String sql){return sql.startsWith("SELECT")?sdk.reviewSql(sql):sdk.reviewMutationSql(sql);}
    @ParameterizedTest @ValueSource(strings={
        "SELECT * FROM t WHERE a=b='abc'", "SELECT '🐱' FROM t WHERE flag=1 OR a=b='abc' ORDER BY id",
        "UPDATE t SET flag=1 WHERE a=b='abc' AND id=9", "DELETE FROM t WHERE id=9 AND a=b='abc'"})
    void pointsToOriginalComparisonWithoutReturningNormalizedText(String sql){
        var findings=review(sql);
        var hits=findings.stream().filter(x->x.code().equals("RES.009")).toList();
        assertEquals(1,hits.size());
        assertEquals("a=b='abc'",hits.getFirst().evidence().getFirst().value());
        for(var f:findings)for(var e:f.evidence())if(e.metric().equals("fragment"))
            assertEquals(sql.substring(e.span().start(),e.span().end()),e.value());
    }
    @Test void distinctSpansAndIndependentFindingsSurviveCompatibilityParsing(){
        String sql="SELECT * FROM t WHERE x.a = x.b = 0 OR k=1=2 LIMIT 1001,1";
        var hits=review(sql);
        assertTrue(hits.stream().anyMatch(f->f.code().equals("CLA.003")));
        assertEquals(List.of("x.a = x.b = 0","k=1=2"),hits.stream().filter(f->f.code().equals("RES.009"))
                .map(f->(String)f.evidence().getFirst().value()).toList());
        for(var f:hits)for(var e:f.evidence())if(e.metric().equals("fragment"))
            assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE t SET a=b=1 WHERE k=1","SELECT 'WHERE a=b=c' FROM t WHERE a=b AND b=c",
        "SELECT id FROM t WHERE a=b /* OR x=y=z */ AND b=c","DELETE FROM t WHERE a=b AND b=c"})
    void assignmentsAndSeparateEqualitiesAreNotChains(String sql){
        assertTrue(review(sql).stream().noneMatch(f->f.code().equals("RES.009")));
    }
    @ParameterizedTest @ValueSource(strings={"SELECT * FROM t WHERE a=b=c; SELECT 3","SELECT * FROM t WHERE a=b=c AND )",
        "DELETE FROM t WHERE a=b=c; UPDATE t SET a=0"})
    void rejectsUnsupportedSuffix(String sql){assertThrows(IllegalArgumentException.class,()->review(sql));}
    @Test void compatibilityIsNeverAnOnlineAllowlist(){
        String sql="SELECT id FROM t WHERE a=b=c";
        assertThrows(IllegalArgumentException.class,()->sdk.analyzeOwned(()->{throw new AssertionError("JDBC");},sql,AnalyzeOptions.DEFAULT));
    }
}
