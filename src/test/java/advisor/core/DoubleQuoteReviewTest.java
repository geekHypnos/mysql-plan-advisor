package advisor.core;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DoubleQuoteReviewTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void warnsConditionallyInExpressionContext(){
        for(var fragment:List.of("\" a\"","\"a \"")){
            String sql="SELECT '🐱', "+fragment+" FROM t";
            var hits=sdk.reviewSql(sql).stream().filter(f->f.code().equals("ARG.009")).toList();
            assertEquals(1,hits.size());var e=hits.getFirst().evidence().getFirst();
            assertEquals(fragment,sql.substring(e.span().start(),e.span().end()));
            assertTrue(hits.getFirst().recommendation().contains("ANSI_QUOTES"));
        }
    }
    @Test void quotedObjectNamesAliasesAndCommentsAreNotStringExpressions(){
        for(var sql:List.of("SELECT t.\" a\" FROM t","SELECT 1 AS \" x\"","SELECT a FROM \" t\"",
                "SELECT 'x' /* \" a\" */","SELECT \"a b\"","SELECT ` a` FROM t")){
            assertFalse(sdk.reviewSql(sql).stream().anyMatch(f->f.code().equals("ARG.009")),sql);
        }
    }
}
