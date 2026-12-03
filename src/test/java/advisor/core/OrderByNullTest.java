package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class OrderByNullTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void insertsAfterHavingBeforeTrailingComment(){
        String sql="SELECT '🐱', k, COUNT(*) FROM t GROUP BY k HAVING COUNT(*)>1 /* tail */;";
        var c=sdk.rewriteUnorderedGroups(sql,true);
        assertEquals(sql.replace("1 /*","1 ORDER BY NULL /*"),c.candidateSql());
        assertEquals("PENDING_VALIDATION",c.status());
        assertEquals(1,c.evidence().size());
    }
    @Test void eachGroupedBlockKeepsItsOwnOrdering(){
        String sql="SELECT k FROM (SELECT k FROM t GROUP BY k) s GROUP BY k";
        assertEquals(sql.replace("GROUP BY k","GROUP BY k ORDER BY NULL"),sdk.rewriteUnorderedGroups(sql,true).candidateSql());
        String ordered=sql+" ORDER BY k";
        assertEquals(ordered.replace("k)","k ORDER BY NULL)"),sdk.rewriteUnorderedGroups(ordered,true).candidateSql());
    }
    @Test void bareUnionArmsKeepSetLevelOrdering(){
        String sql="SELECT k FROM t GROUP BY k UNION ALL SELECT k FROM u GROUP BY k ORDER BY k";
        assertEquals("(SELECT k FROM t GROUP BY k ORDER BY NULL) UNION ALL (SELECT k FROM u GROUP BY k ORDER BY NULL) ORDER BY k",
                sdk.rewriteUnorderedGroups(sql,true).candidateSql());
    }
    @Test void explicitAgreementRequired(){assertThrows(IllegalArgumentException.class,()->sdk.rewriteUnorderedGroups("select k from t group by k",false));}
    @ParameterizedTest @ValueSource(strings={"select k from t","select k from t group by k order by k",
        "select k from t group by k limit 1","select * from (select k from t group by k) x limit 1",
        "select k from t group by k union all select k from u limit 1","select k from t group by k; delete from t",
        "select /*!80000 distinct */ k from t group by k"})
    void notACandidate(String sql){assertThrows(IllegalArgumentException.class,()->sdk.rewriteUnorderedGroups(sql,true));}
}
