package advisor.core;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnionAllRewriteTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void explicitContractAndOnlyChangedTokens(){
        String sql="SELECT '🐱 UNION' AS tag FROM a UNION /* retain */ DISTINCT SELECT tag FROM b\nUnIoN SELECT tag FROM c UNION ALL SELECT tag FROM d ORDER BY tag;";
        var c=sdk.rewriteUnionAll(sql,true);
        assertEquals(sql.replace("*/ DISTINCT","*/ ALL").replace("UnIoN SELECT","UnIoN ALL SELECT"),c.candidateSql());
        assertEquals("PENDING_VALIDATION",c.status());
        assertEquals(List.of("DISTINCT","UnIoN"),c.evidence().stream().map(e->sql.substring(e.span().start(),e.span().end())).toList());
        assertFalse(c.preconditions().isEmpty());
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteUnionAll(sql,false));
    }
    @Test void descendsOnlyIntoSetOperandsNotIntoReadSources(){
        String inner="SELECT v FROM x UNION SELECT v FROM y";
        String sql="SELECT v FROM ("+inner+") d UNION (SELECT v FROM a UNION DISTINCT SELECT v FROM b)";
        var candidate=sdk.rewriteUnionAll(sql,true);
        assertEquals("SELECT v FROM ("+inner+") d UNION ALL (SELECT v FROM a UNION ALL SELECT v FROM b)",candidate.candidateSql());
        assertEquals(2,candidate.evidence().size());
    }
    @Test void noSilentChangesToPagingDedupOrOtherOperations(){
        for(String sql:List.of("select a from x", "select a from x union all select a from y",
                "select a from x intersect select a from y", "select a from x union select a from y limit 10",
                "select a from x union select a from y order by a limit 10 offset 1",
                "select a from x union select a from y; delete from x",
                "select a from x union /*!distinct*/ select a from y"))
            assertThrows(IllegalArgumentException.class,()->sdk.rewriteUnionAll(sql,true),sql);
    }
    @Test void sharedCteDoesNotInheritTheOuterDuplicateContract(){
        String prefix="WITH q AS (SELECT v FROM x UNION DISTINCT SELECT v FROM y) ";
        String left=prefix+"SELECT v FROM q";
        String sql=left+" UNION SELECT v FROM q";
        var candidate=sdk.rewriteUnionAll(sql,true);
        assertEquals(left+" UNION ALL SELECT v FROM q",candidate.candidateSql());
        assertEquals(List.of(sql.lastIndexOf("UNION")),candidate.evidence().stream().map(e->e.span().start()).toList());
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteUnionAll(left,true));
        assertThrows(IllegalArgumentException.class,()->sdk.rewriteUnionAll(sql.replace("WITH q","WITH RECURSIVE q"),true));
    }
}
