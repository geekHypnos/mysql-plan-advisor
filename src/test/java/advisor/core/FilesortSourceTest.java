package advisor.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FilesortSourceTest {
    private static Finding sort(String sql,String op){
        String json="{\"query_block\":{\""+op+"\":{\"using_filesort\":true,\"table\":{\"table_name\":\"t\"}}}}";
        return new MysqlAdvisor().analyzeExplain(sql,json).findings().getFirst();
    }
    @Test void retainsExactClauseAndPlanEvidence(){
        String clause="OrDeR\n By t.id DESC, t.d ASC";
        String sql="select '中文😀 ORDER BY', id from t "+clause+" limit 1;";
        var hit=sort(sql,"ordering_operation");
        assertTrue(hit.evidence().contains(Evidence.plan("root/ordering_operation","using_filesort",true,"boolean")));
        var e=hit.evidence().stream().filter(x->x.span()!=null).findFirst().orElseThrow();
        assertEquals(clause,e.value());assertEquals(clause,sql.substring(e.span().start(),e.span().end()));
    }
    @Test void ambiguousOrAbsentClauseStaysPlanOnly(){
        for(var hit:new Finding[]{sort("select id from t order by id","grouping_operation"),
            sort("select id from t where exists(select 1 from x) order by id","ordering_operation"),
            sort("select 'order by' from t","ordering_operation")})
            assertTrue(hit.evidence().stream().allMatch(e->e.path()!=null));
    }
}
