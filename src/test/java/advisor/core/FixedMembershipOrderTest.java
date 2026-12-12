package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FixedMembershipOrderTest {
    private final MysqlAdvisor advisor=new MysqlAdvisor();
    private List<Finding> review(String sql){
        return sql.startsWith("SELECT") || sql.startsWith("(")
                ?advisor.reviewSql(sql,ReviewLimits.DEFAULT,true)
                :advisor.reviewMutationSql(sql,DdlReviewPolicy.DEFAULT,ReviewLimits.DEFAULT,true);
    }
    private List<String> fragments(String sql,String code){
        return review(sql).stream().filter(f->f.code().equals(code)).flatMap(f->f.evidence().stream())
                .map(e->sql.substring(e.span().start(),e.span().end())).toList();
    }
    @Test void unionOrderingMustNotReplaceEitherArmsInFinding(){
        String large="k IN (1,2,3,4,5,6,7,8,9,10,11)";
        String left="SELECT id FROM t WHERE "+large+" UNION ALL SELECT id FROM u ORDER BY id IN (NULL)";
        assertEquals(List.of(large),fragments(left,"ARG.005"));
        assertEquals(List.of(),fragments(left,"ARG.004"));
        String right="SELECT id FROM t UNION ALL SELECT id FROM u WHERE id IN (NULL) ORDER BY "+large;
        assertEquals(List.of("id IN (NULL)"),fragments(right,"ARG.004"));
        assertEquals(List.of(),fragments(right,"ARG.005"));
        assertTrue(advisor.reviewSql(left).stream().anyMatch(f->f.code().equals("ARG.004")));
    }
    @Test void onlyGlobalTermsExcludedEvenForNestedUnionAndInsertSource(){
        for(String q:List.of("SELECT id FROM t UNION ALL SELECT id FROM u ORDER BY id NOT IN (NULL)",
                "(SELECT id FROM t) UNION (SELECT id FROM u) ORDER BY id NOT IN (NULL)",
                "INSERT INTO d SELECT id FROM t UNION SELECT id FROM u ORDER BY id NOT IN (NULL)",
                "SELECT k FROM v WHERE k IN (SELECT id FROM t UNION SELECT id FROM u ORDER BY id NOT IN (NULL))")){
            assertEquals(List.of(),fragments(q,"ARG.004"),q);
            assertEquals(List.of(),fragments(q,"ARG.011"),q);
        }
        var q="SELECT id FROM t UNION ALL (SELECT id FROM u ORDER BY id NOT IN (NULL) LIMIT 1)";
        assertEquals(List.of("id NOT IN (NULL)"),fragments(q,"ARG.004"));
        assertEquals(List.of("id NOT IN (NULL)"),fragments(q,"ARG.011"));
        assertEquals(List.of(),fragments("SELECT id FROM t UNION SELECT id FROM u ORDER BY (SELECT k FROM v)","SUB.001"));
    }
    @Test void renderedOrderByAndAliasesDoNotImplyNameResolution(){
        for(String sql:List.of("SELECT id FROM t ORDER BY CASE WHEN id IN (NULL) THEN 1 ELSE 2 END",
                "SELECT id+1 AS k FROM t ORDER BY K","SELECT id+1 AS k FROM t ORDER BY t.k",
                "SELECT id FROM t UNION SELECT id FROM u ORDER BY ABS(id)"))
            assertEquals(List.of(),fragments(sql,"CLA.009"),sql);
        assertEquals(List.of("k","id+1 AS k"),fragments(
                "SELECT id+1 AS k FROM t WHERE EXISTS (SELECT k FROM u ORDER BY k)","CLA.009"));
        for(String verb:List.of("SELECT id FROM t","UPDATE t SET id=1","DELETE FROM t","INSERT INTO d SELECT id FROM t"))
            assertEquals(List.of("ABS(id)"),fragments(verb+" WHERE k=1 ORDER BY ABS(id) LIMIT 1","CLA.009"),verb);
    }
}
