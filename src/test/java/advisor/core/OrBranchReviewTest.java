package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class OrBranchReviewTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final MetadataReader meta=new MetadataReader(Map.of("t",Map.of("id","int","v","bigint","name","varchar")),Map.of(),List.of());
    AnalysisReport report(String where){return MysqlAdvisor.report(SelectGuard.parse("SELECT id FROM t WHERE "+where),OrToInTest.PLAN,AnalyzeOptions.DEFAULT,meta);}
    String replacement(String where){return report(where).rewriteCandidates().getFirst().candidateSql().split(" WHERE ",2)[1];}

    // Fixed SOAR advisor/heuristic_test.go: TestRuleORUsage uses two different columns.
    @ParameterizedTest @ValueSource(strings={"SELECT c1,c2,c3 FROM tab WHERE c1 = 14 OR c2 = 17;",
        "SELECT (id=1 OR v=2) AS flag FROM t","SELECT id FROM t HAVING id=1 OR id=2",
        "SELECT id FROM t ORDER BY id=1 OR id=2","SELECT id FROM t WHERE (id=2 OR v=4) OR (id=3 OR v=9)","SELECT id FROM t JOIN u ON t.id=u.id OR t.v=u.v",
        "SELECT id FROM t WHERE EXISTS (SELECT 1 FROM u WHERE u.id=2 OR u.v=4)"})
    void staticAdviceDoesNotRequireTheOrToBeRewritable(String sql){
        var found=sdk.reviewSql(sql).stream().filter(f->f.code().equals("ARG.008")).toList();
        assertEquals(1,found.size());
        var e=found.getFirst().evidence().getFirst();
        assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
    }
    @ParameterizedTest @ValueSource(strings={
        "kind='m' OR (kind='f' AND label LIKE 'B%')",
        "(kind='f' AND label LIKE 'B%') OR kind='m'",
        "kind='m' OR (( kind='f' AND label LIKE 'B%' ))"})
    void nestedBooleanBranchKeepsItsDelimiters(String branch){
        String prefix="SELECT '🐱' FROM t WHERE id>0 AND (";
        String sql=prefix+branch+") AND id<9";
        var hits=sdk.reviewSql(sql).stream().filter(f->f.code().equals("ARG.008")).toList();
        assertEquals(1,hits.size());
        var e=hits.getFirst().evidence().getFirst();
        assertEquals(branch,e.value());
        assertEquals(new Evidence.Span(prefix.length(),prefix.length()+branch.length()),e.span());
    }
    @Test void keywordInStringOrCommentIsNotAPredicate(){
        assertTrue(sdk.reviewSql("SELECT 'OR' FROM t /* OR */ WHERE id=1").stream().noneMatch(f->f.code().equals("ARG.008")));
    }
    @Test void groupsSeparatedSameColumnBranchesButNeverDifferentColumns(){
        assertEquals("id IN (1, 3) OR v IN (1, 2)",replacement("id=1 OR v=1 OR v=2 OR id=3"));
        assertEquals("id=1 OR v IN (1, 2)",replacement("id=1 OR v=1 OR v=2"));
        assertTrue(report("id=1 OR v=1").rewriteCandidates().isEmpty());
    }
    @Test void combinesExistingListsAndPreservesLiteralTextAndDuplicates(){
        assertEquals("id IN (9, 2, 2, 7)",replacement("id IN (9,2) OR id IN (2,7)"));
        assertEquals("name IN ('a''b', '🐱', 'a''b')",replacement("name='a''b' OR name IN ('🐱','a''b')"));
    }
    @Test void keywordsAfterRemovedParenthesesDoNotFuse(){
        String sql="SELECT id FROM t WHERE(id=1 OR id=2 OR v=3)ORDER BY id";
        var r=MysqlAdvisor.report(SelectGuard.parse(sql),OrToInTest.PLAN,AnalyzeOptions.DEFAULT,meta);
        assertEquals("SELECT id FROM t WHERE id IN (1, 2) OR v=3 ORDER BY id",r.rewriteCandidates().getFirst().candidateSql());
    }
    @Test void eachAndRegionProducesAnIndependentWholeStatement(){
        String where="(id=1 OR id=2) AND (v=3 OR v=4)";
        var r=report(where);
        assertEquals(List.of("SELECT id FROM t WHERE (id IN (1, 2)) AND (v=3 OR v=4)",
            "SELECT id FROM t WHERE (id=1 OR id=2) AND (v IN (3, 4))"),
            r.rewriteCandidates().stream().map(RewriteCandidate::candidateSql).toList());
        for(var c:r.rewriteCandidates())assertTrue(r.findings().stream()
            .filter(f->f.code().equals("ARG.008")).anyMatch(f->c.sourceSpan()==f.evidence().getFirst().span()));
    }
    @ParameterizedTest @ValueSource(strings={"id=1 OR id='2'","name=12 OR name=13","id='1' OR id='2'",
        "id=1 OR id IS NULL","id!=1 OR id!=2","id=1 OR (v=3 AND id=2)","id=1 OR id=?",
        "id=1 OR unknown_column=2 OR id=3"})
    void refusesMixedTypesUnknownBindingsAndBooleanBoundaries(String where){
        assertTrue(report(where).rewriteCandidates().isEmpty());
    }
}
