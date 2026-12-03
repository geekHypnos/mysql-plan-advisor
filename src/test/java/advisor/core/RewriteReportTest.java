package advisor.core;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RewriteReportTest {
    @Test void bothConsumersUseOriginalMatchLocation(){
        var q=SelectGuard.parse(YearRangeRewriteTest.SQL);
        var m=new MetadataReader(Map.of("t",Map.of("id","int","d","date")),Map.of(),List.of());
        var facts=ColumnResolver.resolve(q,m.columns());
        var result=SqlRules.run(q,facts,AnalyzeOptions.DEFAULT,MetadataReader.EMPTY);
        assertEquals(1,result.years().size());
        var match=result.years().getFirst();
        assertSame(facts.predicates().getFirst().expression(),match.predicate());
        assertSame(match.span(),result.findings().getFirst().evidence().getFirst().span());
        var candidate=SqlRewriter.candidates(q,facts.blockCount(),List.of(match),m,new ArrayList<>()).getFirst();
        assertSame(match.span(),candidate.sourceSpan());assertEquals(match.block(),candidate.blockId());
        var json=new ObjectMapper().valueToTree(candidate);
        assertEquals("YEAR_EQ_TO_RANGE",json.get("ruleCode").asText());
        assertFalse(json.get("validationSteps").isEmpty());
    }
}
