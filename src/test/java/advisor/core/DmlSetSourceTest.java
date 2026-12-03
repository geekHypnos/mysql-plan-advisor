package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.core.StatementRewriteSequence.Rule.*;
import static org.junit.jupiter.api.Assertions.*;

class DmlSetSourceTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @ValueSource(strings={"SELECT k FROM a UNION ALL SELECT k FROM b ORDER BY k LIMIT 2",
            "(SELECT '🐱', k FROM a UNION DISTINCT SELECT '🐱', k FROM b)","SELECT k FROM a UNION SELECT k FROM b",
            "(SELECT k FROM a WHERE k=?)"})
    void returnsExactSourceIncludingSetTailAndParentheses(String src){
        for(var verb:List.of("INSERT","REPLACE")){
            String sql=verb+" INTO dst "+src+";";
            var c=sdk.previewDml(sql);
            assertEquals("ACCESS_PREVIEW_ONLY",c.status());assertEquals(src,c.candidateSql());
            var e=c.evidence().getFirst();assertEquals(src,sql.substring(e.span().start(),e.span().end()));
        }
    }
    @Test void sourceMultiplicityChangesOnlyByOptInAndRemainsAPreview(){
        var sql="REPLACE INTO dst SELECT k FROM a UNION SELECT k FROM b";
        var r=sdk.rewriteStatement(sql,Set.of(DML_TO_SELECT,UNION_ALL_ACCEPT_DUPLICATES));
        assertEquals("SELECT k FROM a UNION ALL SELECT k FROM b",r.outcome().orElseThrow().sql());
        assertEquals("ACCESS_PREVIEW_ONLY",r.outcome().orElseThrow().status());
        assertTrue(r.outcome().orElseThrow().preconditions().stream().anyMatch(n->n.contains("重复")));
    }
    @ParameterizedTest @ValueSource(strings={"VALUES ((SELECT k FROM src))","VALUES (1),(unknown_fn(1))",
            "SELECT 1 UNION SELECT 2,3","SELECT 1 UNION SELECT k FROM b FOR UPDATE",
            "SELECT 1 UNION SELECT unknown_fn(1)","SELECT 1 UNION SELECT 2 INTO OUTFILE 'x'",
            "SELECT k FROM a INTERSECT SELECT k FROM b","SELECT k FROM a UNION SELECT k FROM b ON DUPLICATE KEY UPDATE v=(SELECT k FROM c)"})
    void rejectsMisleadingPlaceholdersAndUnvalidatedReadShapes(String src){
        assertThrows(IllegalArgumentException.class,()->sdk.previewDml("INSERT INTO dst "+src));
    }
    @Test void literalReplaceRowsRemainLabelledPlaceholder(){
        assertEquals("SELECT 1 FROM DUAL",sdk.previewDml("REPLACE INTO dst VALUES (?,DEFAULT),(-2,'🐱')").candidateSql());
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,"SELECT k FROM a UNION SELECT k FROM b"));
    }
}
