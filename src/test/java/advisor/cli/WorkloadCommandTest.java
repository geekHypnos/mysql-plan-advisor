package advisor.cli;
import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
class WorkloadCommandTest {
    JsonNode run(String type) throws Exception {
        StringWriter out=new StringWriter(),err=new StringWriter();
        String file=Path.of(getClass().getResource("/workload/"+type+".fixture.json").toURI()).toString();
        assertEquals(0,Main.run(new String[]{"workload","--digest",file,"--format","json"},
            new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),(a,b,c)->{throw new AssertionError("JDBC");}));
        assertFalse(out.toString().contains("flag=1"));assertFalse(out.toString().contains("SHOW CREATE"));assertTrue(err.toString().isEmpty());
        return new ObjectMapper().readTree(out.toString());
    }
    @Test void reportsRankedUpdateWithoutRunningIt() throws Exception {
        var r=run("json"); assertEquals("IMPORTED",r.path("rankingScope").asText());
        assertEquals("REPORT",r.path("denominatorScope").asText());
        assertEquals(2,r.path("selectedCount").asInt());assertEquals(2,r.at("/coverage/selectedDenominator").asInt());
        assertTrue(r.at("/coverage/withFinding").asInt()>0);assertEquals(0,r.at("/coverage/resultCompared").asInt(-1));
        assertEquals("$.classes[0]",r.at("/items/0/sourceClassPath").asText());
        var first=r.at("/items/0");assertEquals(1,first.path("rank").intValue());
        assertTrue(first.path("findings").toString().contains("CLA.015"));
        assertEquals("OFFLINE_MODE",first.at("/verification/reasonCode").asText());
    }
    @Test void upstreamRowsExaminedLimitCanOmitTheActualHighestLatencyClass() throws Exception {
        var r=run("ranked-by-rows");
        assertEquals("IMPORTED",r.path("rankingScope").asText());assertEquals("REPORT",r.path("denominatorScope").asText());
        assertEquals(1,r.path("importedCount").asInt());assertEquals(1,r.path("items").size());
        assertEquals(46.000003,r.path("denominatorSeconds").doubleValue(),1e-10);
        assertEquals(10.000003,r.at("/items/0/totalSeconds").doubleValue(),1e-10);
        assertEquals(21.74,r.at("/items/0/sharePct").doubleValue(),1e-10);
    }
    @Test void publicTextAndJsonMatchTheSameReviewedOfflineReport() throws Exception{
        var evidence=Path.of("benchmarks/business-sql/acceptance/2026-12-05-workload-no-db");
        String input=Path.of(getClass().getResource("/workload/json.fixture.json").toURI()).toString();
        var json=new ObjectMapper();
        assertEquals(json.readTree(evidence.resolve("offline-report.json").toFile()),run("json"));
        var out=new StringWriter();var err=new StringWriter();
        assertEquals(0,Main.run(new String[]{"workload","--digest",input,"--format","text"},
                new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),(u,n,p)->{throw new AssertionError("JDBC");}));
        assertEquals(Files.readString(evidence.resolve("offline-report.txt")).lines().toList(),out.toString().lines().toList());
        assertEquals("",err.toString());
    }
    @Test void malformedReportReturnsTwoAndKeepsStdoutEmpty(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception{
        var file=tmp.resolve("bad.json");Files.writeString(file,"{");
        var out=new StringWriter();var err=new StringWriter();
        assertEquals(2,Main.run(new String[]{"workload","--digest",file.toString(),"--format","json"},
                new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),(u,n,p)->{throw new AssertionError("JDBC");}));
        assertTrue(out.toString().isEmpty());assertTrue(err.toString().contains("pt-query-digest JSON"));
    }
    @Test void anonymousIsNotEvidenceOfNoProblems() throws Exception {
        var r=run("json-anon");assertEquals("NO_SAMPLE",r.at("/items/0/rewrite/reasonCode").asText());
    }
}
