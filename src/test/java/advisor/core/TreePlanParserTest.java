package advisor.core;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class TreePlanParserTest {
    @Test void retainsTreeAndPerLoopMetrics() throws Exception {
        try(var in=getClass().getResourceAsStream("/fixtures/runtime-multiloop.tree")){
            var root=TreePlanParser.parse(new String(in.readAllBytes(),StandardCharsets.UTF_8)).root();
            assertEquals(2,root.children().size());
            var n=root.children().get(1);
            assertEquals("root/1",n.path());assertEquals("Filter: (b.id = a.id)",n.operation());
            assertEquals(0.5,n.estimatedRowsPerLoop().orElseThrow());assertEquals(0.5,n.actualRowsPerLoop().orElseThrow());
            assertEquals(0.01,n.firstRowMsPerLoop().orElseThrow());assertEquals(0.15,n.inclusiveMsPerLoop().orElseThrow());
            assertEquals(8L,n.loops().orElseThrow());
            var skipped=n.children().getFirst();assertTrue(skipped.neverExecuted());assertTrue(skipped.loops().isEmpty());
        }
    }
    @Test void missingEstimateIsNotZero(){
        var n=TreePlanParser.parse("-> Sort: t.id  (actual time=0..1 rows=0 loops=1)").root();
        assertTrue(n.estimatedRowsPerLoop().isEmpty());assertEquals(0d,n.actualRowsPerLoop().orElseThrow());
    }
    @ParameterizedTest @ValueSource(strings={"","not a plan","-> A\n-> B","-> A\n    -> B\n  -> C",
        "-> A (actual time=1..2 rows=1 loops=1.5)","-> A (actual time=0..1e999 rows=1 loops=1)"})
    void rejectsMalformed(String input){assertThrows(IllegalArgumentException.class,()->TreePlanParser.parse(input));}
}
