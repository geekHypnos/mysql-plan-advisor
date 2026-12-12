package advisor.cli;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FixedAggregatePolicyTest{
    @TempDir Path dir;
    @Test void normalizedHitAndRawAnchorCanPointToDifferentOriginalFragments()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        var sql="SELECT 'count(a)',count('private_arg') FROM t";
        var row=cli.json.readTree(cli.run(sql,"--soar-rule-policy").out()).at("/items/0");
        var hit=row.path("findings").findParents("code").stream().filter(r->"FUN.005".equals(r.path("code").asText())).findFirst().orElseThrow();
        assertEquals(2,hit.path("locations").size());
        var normalized=hit.at("/locations/0/span");var raw=hit.at("/locations/1/span");
        assertEquals("count('private_arg')",sql.substring(normalized.get("start").asInt(),normalized.get("end").asInt()));
        assertEquals("count(a)",sql.substring(raw.get("start").asInt(),raw.get("end").asInt()));
        assertFalse(row.toString().contains("private_arg"));assertTrue(row.path("candidates").isEmpty());
    }
    @Test void fixedInsertSelectDoesNotMakeFilteredCountIntoAWriteRule()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        var sql="INSERT INTO dst SELECT count(a) FROM t WHERE a>1";
        var row=cli.json.readTree(cli.run(sql,"--soar-rule-policy").out()).at("/items/0");
        var codes=row.path("findings").findValuesAsText("code");
        assertTrue(codes.contains("FUN.005"));assertFalse(codes.contains("FUN.002"));
        assertTrue(row.path("candidates").isEmpty());assertFalse(row.has("measurement"));
    }
    @Test void countAndSumShapesHaveIndependentConsumers()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        for(var s:List.of(List.of("SELECT COUNT(t.a) FROM t WHERE a=1",""),
                List.of("SELECT COUNT(a_b) FROM t WHERE a=1","FUN.002"),List.of("SELECT COUNT(*) FROM t WHERE a=1","FUN.002"),
                List.of("SELECT COUNT(a) FROM t WHERE a=1","FUN.002 FUN.005"),List.of("SELECT a FROM t GROUP BY SUM(col1)","FUN.006"),
                List.of("SELECT ISNULL(SUM(a)) FROM t",""),List.of("SELECT ISNULL( SUM(a) ) FROM t","FUN.006"),
                List.of("SELECT SUM('literal') FROM t","FUN.006"),List.of("SELECT SUM(`a`) FROM t",""),
                List.of("SELECT 'sum(a)' FROM t",""))){
            var row=cli.json.readTree(cli.run(s.get(0),"--soar-rule-policy").out()).at("/items/0");
            var codes=new TreeSet<>(row.path("findings").findValuesAsText("code"));codes.retainAll(Set.of("FUN.002","FUN.005","FUN.006"));
            assertEquals(s.get(1),String.join(" ",codes),s.get(0));assertTrue(row.path("candidates").isEmpty());
        }
    }
}
