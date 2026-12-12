package advisor.core;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
class SurfaceRewriteTest {
    @Test void standardPreservesSensitiveIdentifierAndLiteralCase(){
        var sdk=new MysqlAdvisor();String sql="select   `Mixed`  from   CaseTable where   a='UP' ";
        var got=sdk.standardize(sql);
        assertEquals("standard",got.ruleCode());
        assertTrue(got.candidateSql().contains("`Mixed`"));assertTrue(got.candidateSql().contains("CaseTable"));
        assertTrue(got.candidateSql().contains("'UP'"));assertNotEquals(sql,got.candidateSql());
        assertThrows(IllegalArgumentException.class,()->sdk.standardize("select /* keep */ a from t"));
    }
    @Test void delimiterBelongsOutsideLastTokenButBeforeTrailingComment(){
        var sdk=new MysqlAdvisor();assertEquals("SELECT ';'; -- tail",sdk.finishDelimiter("SELECT ';' -- tail",";").candidateSql());
        assertThrows(IllegalArgumentException.class,()->sdk.finishDelimiter("SELECT ';'; -- tail",";"));
        assertEquals("SELECT ';'$$",sdk.finishDelimiter("SELECT ';'","$$").candidateSql());
        assertThrows(IllegalArgumentException.class,()->sdk.finishDelimiter("SELECT ';'$$","$$"));
        assertThrows(IllegalArgumentException.class,()->sdk.finishDelimiter("SELECT 1; SELECT 2",";"));
        assertThrows(IllegalArgumentException.class,()->sdk.finishDelimiter("SELECT a||b FROM t","||"));
        assertThrows(IllegalArgumentException.class,()->sdk.finishDelimiter("SELECT col$$ -- tail","$$"));
        assertEquals("SELECT '||'||",sdk.finishDelimiter("SELECT '||'","||").candidateSql());
    }
    @Test void compactExpressionsKeepFunctionAdjacencyAndProtectedTokens(){
        var sdk=new MysqlAdvisor();
        assertEquals("SELECT id FROM t WHERE id IN (1, 2)",sdk.standardize("select id from t where id in(1,2)").candidateSql());
        assertEquals("SELECT id FROM t WHERE (a = 1 OR b = 2)",sdk.standardize("select id from t where(a=1 or b=2)").candidateSql());
        assertEquals("INSERT INTO t(a, b) VALUES (1, 2), (3, 4)",sdk.standardize("insert into t(a,b) values(1,2),(3,4)").candidateSql());
        assertEquals("SELECT count(*) FROM t WHERE id IN (1, 2)",sdk.standardize("select count(*) from t where id in(1,2)").candidateSql());
        assertThrows(IllegalArgumentException.class,()->sdk.standardize("select /*+ hint */ a from t where id in(1,2)"));
    }
    @Test void implicitProjectionLabelsRemainSourceExactAcrossBlocks(){
        var sdk=new MysqlAdvisor();
        for(String sql:new String[]{"select (a+b)*id from t where id in(1,2)",
                "select x.`a+b` from (select a+b from t) x",
                "select a+b from t union all select a+b from u",
                "insert into dest select x.`a+b` from (select a+b from t) x"}){
            String candidate=sdk.standardize(sql).candidateSql();
            assertTrue(candidate.contains("a+b"),candidate);
            assertFalse(candidate.contains("a + b"),candidate);
            assertThrows(IllegalArgumentException.class,()->sdk.standardize(candidate));
        }
        assertEquals("SELECT (a + b) * id AS total FROM t",sdk.standardize("select (a+b)*id as total from t").candidateSql());
    }
    @Test void customDelimiterIsNotALexerCommentOrASemicolon(){
        var sdk=new MysqlAdvisor();
        for(String delimiter:new String[]{"//","$$"}){
            for(String sql:new String[]{"SELECT 1","SELECT 1;","SELECT '"+delimiter+"' AS value1","SELECT 'a;b' AS value1"}){
                String result=sdk.finishDelimiter(sql,delimiter).candidateSql();
                assertEquals(sql+delimiter,result);
                assertThrows(IllegalArgumentException.class,()->sdk.finishDelimiter(result,delimiter));
            }
        }
        assertEquals("SELECT 'https://test';",sdk.finishDelimiter("SELECT 'https://test'",";").candidateSql());
        assertThrows(IllegalArgumentException.class,()->sdk.finishDelimiter("SELECT 1// SELECT 2",";"));
        for(String sql:new String[]{"SELECT 1// -- last","SELECT 1// SELECT 2","SELECT 1; SELECT 2","SELECT 1;;"})
            assertThrows(IllegalArgumentException.class,()->sdk.finishDelimiter(sql,"//"),sql);
    }
}
