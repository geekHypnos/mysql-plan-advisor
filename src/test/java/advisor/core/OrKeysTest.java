package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OrKeysTest {
    static final String HEAD="select id from t where ";
    private OrKeys parse(String predicate){
        return new OrKeys(SelectGuard.parseAutomaticSource(HEAD+predicate));
    }
    @Test void rejectBeforeBinding(){
        for(String expr:List.of("1=a or a=1","a=1 or a in (2)","a=1 or a in (2,NULL)","a=1 or a=NULL",
                "a=1 or b=2","a=1 or b=2 or c=3 or a=4","a=1 or a='1'","a=1 or a=2 and b=1",
                "a=1 or a>2 or a=3","a=1 or a=-1","a=1 or a=2 limit 1","a=1 or ".repeat(16)+"a=2"))
            assertThrows(IllegalArgumentException.class,()->parse(expr),expr);
        parse("a=1 or ".repeat(15)+"a=2");
    }
    @Test void independentlyCheckGroups(){
        var q=SelectGuard.parseAutomaticSource(HEAD+"(a=1 or b=1 or b=2) or A=3");
        var shape=new OrKeys(q);
        var md=new MetadataReader(Map.of("t",Map.of("a","tinyint","b","int","id","int")),Map.of(),List.of());
        var matches=SqlRules.run(q,ColumnResolver.resolve(q,md.columns()),AnalyzeOptions.DEFAULT,md);
        var m=matches.orToIn().getFirst();
        var candidate=m.candidate(q,md,new ArrayList<>()).orElseThrow();
        var choice=shape.build(matches,List.of(candidate)).choices().getFirst();
        assertSame(m.predicate().span(),choice.edits().getFirst().span());
        assertTrue(choice.sql().contains("a IN (1, 3) OR b IN (1, 2)"));
        for(String expr:List.of("a IN (1,2) OR b IN (1,3)","a IN (1,3) AND b IN (1,2)","a IN (1,3)",
                "a IN (1,3) OR b IN (1,2) LIMIT 1","a IN (1,3) OR b IN (1,2,2)"))
            assertThrows(IllegalArgumentException.class,()->shape.verify(HEAD+expr));
    }
}
