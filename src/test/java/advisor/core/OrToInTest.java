package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OrToInTest {
    static final String SQL="SELECT '🐱 id=1 OR id=2' FROM t o WHERE (o.id=1 OR (o.id=2 OR o.id=1)) ORDER BY id;";
    static final ExplainPlan PLAN=JsonPlanParser.parse("{\"query_block\":{\"message\":\"fixture\"}}");
    AnalysisReport report(String sql,String type){
        return MysqlAdvisor.report(SelectGuard.parse(sql),PLAN,AnalyzeOptions.DEFAULT,type==null?MetadataReader.EMPTY:
            new MetadataReader(Map.of("t",Map.of("id",type,"v",type)),Map.of(),List.of()));
    }
    @Test void sharesSpanAndPreservesRest(){
        var r=report(SQL,"int");var c=r.rewriteCandidates().getFirst();
        assertEquals("OR_EQ_TO_IN",c.ruleCode());
        assertEquals("SELECT '🐱 id=1 OR id=2' FROM t o WHERE o.id IN (1, 2, 1) ORDER BY id;",c.candidateSql());
        assertSame(c.sourceSpan(),r.findings().stream().filter(f->f.code().equals("ARG.008")).findFirst().orElseThrow().evidence().getFirst().span());
        assertDoesNotThrow(()->SelectGuard.parseOnline(c.candidateSql()));
    }
    @Test void parenthesesCanDelimitWhereKeywordWithoutWhitespace(){
        String candidate=report("select id from t WHERE(id=1 OR id=2)","int").rewriteCandidates().getFirst().candidateSql();
        assertEquals("select id from t WHERE id IN (1, 2)",candidate);
    }
    @Test void noMetadataOrWrongTypeIsDiagnosticOnly(){
        for(String type:new String[]{null,"varchar","datetime"}){
            var r=report(SQL,type);assertTrue(r.rewriteCandidates().isEmpty());
            assertTrue(r.findings().stream().anyMatch(f->f.code().equals("ARG.008")));
            assertFalse(r.warnings().isEmpty());
        }
    }
    @Test void borrowedConnectionUntouchedOnStructuralMiss(){
        var borrowed=(java.sql.Connection)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{java.sql.Connection.class},(p,m,a)->{throw new AssertionError("unexpected JDBC: "+m.getName());});
        for(String sql:List.of("SELECT id FROM t WHERE id=1 OR id IS NULL","SELECT id FROM t WHERE a=1 OR b=2",
                "SELECT id FROM t WHERE a=1 UNION ALL SELECT id FROM u WHERE id=2 OR id IS NULL"))
            assertTrue(assertThrows(IllegalArgumentException.class,()->OrToIn.rewrite(borrowed,sql)).getMessage().contains("未找到"));
    }
    @Test void declinesMixedPredicatesOrInputs(){
        for(String where:List.of("id=1 OR v=2","id=1 OR id='2'","id=1 OR id=?","id=1 OR id>2","id=1 OR id=2 AND v=3"))
            assertTrue(report("select id from t where "+where,"int").rewriteCandidates().isEmpty(),where);
        for(String rhs:List.of("select id from t","1,VERSION()","1,'2'","1,?"))
            assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline("select id from t where id in ("+rhs+")"));
    }

    @Test void mixedDomainOrNeverProducesIn(){
        for(String type:List.of("int","varchar")){
            var r=report("SELECT id FROM t WHERE id=1 OR id='02'",type);
            assertTrue(r.rewriteCandidates().isEmpty());
            assertTrue(r.findings().stream().anyMatch(f->f.code().equals("ARG.008")));
        }
    }
}
