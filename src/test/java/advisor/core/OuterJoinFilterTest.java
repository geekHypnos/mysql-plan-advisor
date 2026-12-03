package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OuterJoinFilterTest {
    static final String L="SELECT * FROM city l LEFT OUTER JOIN country r USING (country_id) WHERE ";
    static final MetadataReader M=new MetadataReader(Map.of("city",Map.of("city_id","int","country_id","int"),
            "country",Map.of("country_id","int","country","varchar")),Map.of(),List.of());
    List<Finding> hits(String sql){
        var report=MysqlAdvisor.report(SelectGuard.parse(sql),JsonPlanParser.parse("{\"query_block\":{\"message\":\"test\"}}"),AnalyzeOptions.DEFAULT,M);
        assertTrue(report.rewriteCandidates().isEmpty());
        return report.findings().stream().filter(f->f.code().equals("JOI.003")).toList();
    }
    @Test void optionalSideIsRequiredAndBothOriginalLocationsArePreserved(){
        for(var p:List.of("r.country='Algeria'","r.country IS NOT NULL","r.country LIKE 'Al%'",
                "r.country_id IN (1,2)","r.country_id BETWEEN 1 AND 2","r.country_id=l.city_id")){
            var sql=L+"l.city_id=59 AND "+p;
            var r=hits(sql);assertEquals(1,r.size(),sql);
            assertEquals(List.of("LEFT OUTER JOIN country r USING (country_id)",p),r.getFirst().evidence().stream().map(Evidence::value).toList());
            for(var e:r.getFirst().evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
        }
    }
    @Test void disjunctionRequiresEveryBranchToRejectTheSameNullExtension(){
        String p="r.country_id>2 OR r.country IS NOT NULL";
        var h=hits(L+p);assertEquals(1,h.size());assertEquals(p,h.getFirst().evidence().get(1).value());
        for(String no:List.of("r.country IS NULL","l.city_id IS NULL","l.city_id=2 OR r.country='a'","country_id=2",
                "EXISTS (SELECT 1 FROM country r WHERE r.country_id=1)"))
            assertTrue(hits(L+no).isEmpty(),no);
        assertTrue(hits("SELECT * FROM city l LEFT JOIN country r ON r.country_id=l.country_id AND r.country='a'").isEmpty());
        assertTrue(hits("SELECT * FROM city l JOIN country r ON r.country_id=l.country_id WHERE r.country='a'").isEmpty());
    }
    @Test void rightJoinChainsCommasAndNestedBlocksUseTheirOwnNullableOperand(){
        assertEquals(1,hits("SELECT * FROM city l RIGHT JOIN country r ON r.country_id=l.country_id WHERE l.city_id>0").size());
        assertTrue(hits("SELECT * FROM city x,city l RIGHT JOIN country r ON r.country_id=l.country_id WHERE x.city_id>0").isEmpty());
        String sql="SELECT * FROM city l LEFT JOIN country a ON l.country_id=a.country_id LEFT JOIN country b ON a.country_id=b.country_id WHERE b.country='a'";
        var hits=hits(sql);assertEquals(1,hits.size());assertTrue(hits.getFirst().evidence().getFirst().value().toString().startsWith("LEFT JOIN country b"));
        assertEquals(1,hits("SELECT * FROM country r WHERE EXISTS (SELECT l.city_id FROM city l LEFT JOIN country r ON r.country_id=l.country_id WHERE r.country_id=3)").size());
    }
    @Test void likeEscapeAndItsOperandShareTheCompleteSourceSpanForBothFindings(){
        String predicate="r.country LIKE '%x' ESCAPE '!'";
        String sql=L+"l.city_id=1 AND "+predicate;
        var r=MysqlAdvisor.report(SelectGuard.parse(sql),JsonPlanParser.parse("{\"query_block\":{\"message\":\"test\"}}"),AnalyzeOptions.DEFAULT,M);
        for(String code:List.of("LEADING_WILDCARD_LIKE","JOI.003")){
            var h=r.findings().stream().filter(f->f.code().equals(code)).findFirst().orElseThrow();
            var span=h.evidence().get(code.equals("JOI.003")?1:0).span();
            assertEquals(predicate,sql.substring(span.start(),span.end()));
        }
    }
    @Test void noMetadataNoCoalescedOrDerivedGuess(){
        var h=new MysqlAdvisor().analyzeExplain(L+"r.country_id=2","{\"query_block\":{\"message\":\"test\"}}");
        assertTrue(h.findings().stream().noneMatch(f->f.code().equals("JOI.003")));
        assertTrue(hits("SELECT * FROM city l LEFT JOIN (SELECT country_id FROM country) r ON l.country_id=r.country_id WHERE r.country_id=2").isEmpty());
    }
}
