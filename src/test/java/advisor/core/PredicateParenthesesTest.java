package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class PredicateParenthesesTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @ValueSource(strings={
        "SELECT (SELECT a FROM t WHERE (a=1) UNION SELECT b FROM u WHERE (b=2)) AS k FROM v",
        "SELECT k FROM v WHERE EXISTS (SELECT a FROM t WHERE (a=1) UNION ALL SELECT b FROM u WHERE (b=2))"})
    void expressionSubqueryRetainsUnionAndScalarOrExistsBoundary(String sql){
        var r=sdk.removePredicateParentheses(sql);
        assertEquals(sql.replace("(a=1)","a=1").replace("(b=2)","b=2"),r.candidateSql());
        assertEquals(java.util.List.of("(a=1)","(b=2)"),r.evidence().stream().map(Evidence::value).toList());
        assertThrows(IllegalArgumentException.class,()->sdk.removePredicateParentheses(sql.replace("(b=2)", "(b=2) FOR UPDATE")));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline(sql));
    }
    @ParameterizedTest @ValueSource(strings={"k IN","k NOT IN","NOT EXISTS"})
    void membershipPolarityAndInnerColumnBindingStayUntouched(String op){
        String sql="SELECT k FROM v WHERE "+op+" (SELECT a FROM t WHERE (t.a=v.k) UNION ALL SELECT b FROM u WHERE (b=2))";
        var r=sdk.removePredicateParentheses(sql);
        assertEquals(sql.replace("(t.a=v.k)","t.a=v.k").replace("(b=2)","b=2"),r.candidateSql());
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline(sql));
        if(!op.equals("NOT EXISTS"))assertThrows(IllegalArgumentException.class,()->sdk.removePredicateParentheses(sql.replace("SELECT a FROM","SELECT a,c FROM").replace("SELECT b FROM","SELECT b,c FROM")));
    }
    @Test void derivedUnionRetainsItsDelimitersAliasesAndLocalBranchScopes(){
        String sql="SELECT d.a FROM (SELECT DISTINCT a FROM t WHERE (a=1) UNION ALL SELECT b FROM u WHERE (b=2)) d WHERE (d.a>0)";
        var r=sdk.removePredicateParentheses(sql);
        assertEquals(sql.replace("(a=1)","a=1").replace("(b=2)","b=2").replace("(d.a>0)","d.a>0"),r.candidateSql());
        assertEquals(java.util.List.of("(a=1)","(b=2)","(d.a>0)"),r.evidence().stream().map(Evidence::value).toList());
        for(String invalid:java.util.List.of(sql.replace("UNION ALL","INTERSECT"),sql.replace("(b=2))","(b=2) FOR UPDATE)")))
            assertThrows(IllegalArgumentException.class,()->sdk.removePredicateParentheses(invalid));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline(sql));
    }
    @Test void distinctUnionBranchesKeepTheirDuplicatePolicies(){
        String sql="SELECT DISTINCT a FROM t WHERE (a=1) UNION ALL SELECT DISTINCT b FROM u WHERE (b=2)";
        var result=sdk.removePredicateParentheses(sql);
        assertEquals("SELECT DISTINCT a FROM t WHERE a=1 UNION ALL SELECT DISTINCT b FROM u WHERE b=2",result.candidateSql());
        assertEquals(java.util.List.of("(a=1)","(b=2)"),result.evidence().stream().map(Evidence::value).toList());
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline("SELECT DISTINCT a FROM t WHERE (a=1)"));
        assertThrows(IllegalArgumentException.class,()->sdk.removePredicateParentheses("SELECT DISTINCT a FROM t WHERE (a=1) FOR UPDATE"));
    }
    @Test void removesOnlyRedundantBooleanParentheses(){
        String sql="select '🐱(x)' from t where ((a=1 or b=2)) and ((c=?))";
        var r=sdk.removePredicateParentheses(sql);
        assertEquals("select '🐱(x)' from t where (a=1 or b=2) and c=?",r.candidateSql());
        assertEquals(3,r.evidence().size());
    }
    @Test void groupedHavingAndWhereKeepIndependentEvidence(){
        String sql="SELECT k, COUNT(*) AS n FROM t WHERE (k>?) GROUP BY k HAVING ((n>1) OR (k=?)) AND (COUNT(*)>?)";
        var r=sdk.removePredicateParentheses(sql);
        assertEquals("SELECT k, COUNT(*) AS n FROM t WHERE k>? GROUP BY k HAVING (n>1 OR k=?) AND COUNT(*)>?",r.candidateSql());
        assertEquals(java.util.List.of("(k>?)","(n>1)","(k=?)","(COUNT(*)>?)"),r.evidence().stream().map(Evidence::value).toList());
        assertThrows(IllegalArgumentException.class,()->SelectGuard.predicateBranches(sql,true));
    }
    @Test void unionHavingDoesNotAlterSiblingsOrFunctionArgumentDelimiters(){
        String sql="SELECT k FROM t GROUP BY k HAVING (SUM(v)>1) UNION ALL SELECT k FROM u GROUP BY k HAVING MAX(v)>2";
        assertEquals(sql.replace("(SUM(v)>1)","SUM(v)>1"),sdk.removePredicateParentheses(sql).candidateSql());
    }
    @Test void nestedQueryBlocksKeepSubqueryDelimitersAndOriginalSpans(){
        String sql="SELECT d.a FROM (SELECT a FROM u WHERE (u.k=?)) d JOIN v ON (d.a=v.a) "+
                "WHERE EXISTS (SELECT 1 FROM w WHERE (w.a=d.a) AND (w.b=2 OR w.b=3))";
        var r=sdk.removePredicateParentheses(sql);
        assertEquals(sql.replace("(u.k=?)","u.k=?").replace("(d.a=v.a)","d.a=v.a").replace("(w.a=d.a)","w.a=d.a"),r.candidateSql());
        assertEquals(java.util.List.of("(u.k=?)","(d.a=v.a)","(w.a=d.a)"),r.evidence().stream().map(Evidence::value).toList());
        for(var e:r.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
    }
    @Test void scalarProjectionAndParenthesizedJoinedSourceKeepTheirBoundaries(){
        String sql="SELECT (SELECT x FROM q WHERE (q.id=?)) AS v FROM (a JOIN b ON (a.id=b.id))";
        assertEquals(sql.replace("(q.id=?)","q.id=?").replace("(a.id=b.id)","a.id=b.id"),sdk.removePredicateParentheses(sql).candidateSql());
    }
    @Test void neverFusesTokens(){
        var r=sdk.removePredicateParentheses("select a from t WHERE(a=1)AND(b=2)");
        assertEquals("select a from t WHERE a=1 AND b=2",r.candidateSql());
    }
    @Test void andBindsMoreStrongly(){
        var r=sdk.removePredicateParentheses("select a from t where (a=1 and b=2) or c=3");
        assertEquals("select a from t where a=1 and b=2 or c=3",r.candidateSql());
    }
    @ParameterizedTest @ValueSource(strings={"select a from t where (a=1 or b=2) and c=3","select a from t where id in (1,2)",
        "select a from t where year(d)=2024","select '(a)' from t","select a from t where a=(1)",
        "delete from t where (a=1)","select a from t where (a=1); delete from t"})
    void noCandidate(String sql){assertThrows(IllegalArgumentException.class,()->sdk.removePredicateParentheses(sql));}
}
