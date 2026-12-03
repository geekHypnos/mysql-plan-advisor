package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class BooleanFilterTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @ValueSource(strings={"1=1 OR 2=3","1=1 AND 3=3 OR 2=3","1=1 OR 2=3 AND 3=3","NULL OR TRUE",
            "'a'='a' OR 'b'='b'"})
    void allTrueSelectDropsTheOuterFilterNotJustOneOrArm(String filter){
        String sql="select count(v) from t where "+filter+" order by 1;";
        var r=sdk.removeTrueFilters(sql);
        assertEquals("select count(v) from t order by 1;",r.candidateSql());
        assertEquals(filter,r.evidence().getFirst().value());
    }
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
            "FALSE OR v=?|v=?", "v=? OR 2<1|v=?", "(1=0 OR v=?) AND (TRUE AND k=?)|(v=?) AND (k=?)",
            "(('a'='a' OR 'b'='b') AND a='b')|(a='b')","0 AND NULL|0","NULL AND TRUE|NULL",
            "(NULL OR TRUE) OR v=?|1 OR v=?", "v=? AND (FALSE OR FALSE)|v=? AND 0",
            "(NULL OR FALSE) OR v=?|NULL OR v=?", "NULL OR FALSE|NULL","(2>3 AND 4=4) OR a IS NULL|a IS NULL","'x'!='x' OR v BETWEEN 2 AND 7|v BETWEEN 2 AND 7"})
    void appliesOnlyTruthTableIdentities(String filter,String expected){
        var q="select '🐱' from t where "+filter;
        var r=sdk.removeTrueFilters(q);assertEquals("select '🐱' from t where "+expected,r.candidateSql());
        for(var e:r.evidence())assertEquals(e.value(),q.substring(e.span().start(),e.span().end()));
    }
    @ParameterizedTest @ValueSource(strings={"NULL OR v=?", "0 AND v=?", "1=1 OR v=?", "FALSE AND EXISTS (SELECT id FROM u)",
            "'A'='a' AND a=?", "v=v OR k=?", "'abc'!=1 AND k=?"})
    void neverDeletesUnknownOrBindingSensitiveBranches(String filter){
        assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters("select id from t where "+filter));
    }
    @Test void writesKeepGuardAndBindingsEvenWhenWholeTreeIsConstant(){
        var rules=Set.of(StatementRewriteSequence.Rule.ALWAYS_TRUE);
        for(String s:List.of("DELETE FROM t WHERE 1=1 OR 2=3","UPDATE t SET a=? WHERE ('a'='a' AND TRUE)"))
            assertTrue(sdk.rewriteStatement(s,rules).outcome().isEmpty());
        assertEquals("DELETE FROM t WHERE 0",sdk.rewriteStatement("DELETE FROM t WHERE 0 AND NULL",rules).outcome().orElseThrow().sql());
        assertEquals("UPDATE t SET a=? WHERE k=?",sdk.rewriteStatement("UPDATE t SET a=? WHERE 0=1 OR k=?",rules).outcome().orElseThrow().sql());
    }
    @Test void neverNarrowsAnAlwaysTrueOrToItsColumnBranch(){
        String sql="SELECT v FROM t WHERE 'a'='a' OR ('b'='b' AND a='b')";
        assertEquals("SELECT v FROM t WHERE 'a'='a' OR (a='b')",sdk.removeTrueFilters(sql).candidateSql());
    }
    @Test void exhaustiveThreeValuedPairsIncludingParenthesizedNestedTrees(){
        // Explicit SQL truth tables: 0=false, 1=true, 2=unknown. No production evaluator.
        int[][] and={{0,0,0},{0,1,2},{0,2,2}},or={{0,1,2},{1,1,1},{2,1,2}};
        String[] literal={"FALSE","TRUE","NULL"};
        for(int a=0;a<3;a++)for(int b=0;b<3;b++)for(int c=0;c<3;c++){
            String expr="("+literal[a]+" OR "+literal[b]+") AND "+literal[c];
            String candidate=sdk.removeTrueFilters("SELECT id FROM t WHERE "+expr+" ORDER BY id").candidateSql();
            String filter=switch(and[or[a][b]][c]){case 0 -> " WHERE 0";case 1 -> "";default -> " WHERE NULL";};
            assertEquals("SELECT id FROM t"+filter+" ORDER BY id",candidate,expr);
        }
    }
    @Test void noImplicitNumericConversionsOrChangesToOnlineGrammar(){
        for(String sql:List.of("SELECT id FROM t WHERE '2'=2","SELECT id FROM t WHERE 1=1 OR id=?"))
            assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters(sql));
        for(String sql:List.of("SELECT id FROM t WHERE NULL","SELECT id FROM t WHERE TRUE")){
            assertThrows(IllegalArgumentException.class,()->sdk.explain(null,sql));
            assertThrows(IllegalArgumentException.class,()->sdk.explainAnalyze(()->{throw new AssertionError("database");},sql,VerifyOptions.DEFAULT));
        }
    }
    @Test void keywordBoundaryAndUnaffectedSubquerySurvive(){
        assertEquals("SELECT id FROM t WHERE id=?",sdk.removeTrueFilters("SELECT id FROM t WHERE(0)OR id=?").candidateSql());
        String inner="EXISTS (SELECT id FROM u WHERE 1=1 OR 2=3)";
        assertEquals("select a from t where "+inner,sdk.removeTrueFilters("select a from t where 0 OR "+inner).candidateSql());
    }
}
