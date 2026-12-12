package advisor.cli;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AuditGateTest {
    @TempDir Path dir;
    JsonNode run(String sql,int expected,String...opts)throws Exception{
        var f=Files.writeString(dir.resolve("input.sql"),sql);
        var args=new ArrayList<>(List.of("audit","--sql-file",f.toString()));args.addAll(List.of(opts));
        var out=new StringWriter();var err=new StringWriter();
        int rc=Main.run(args.toArray(String[]::new),new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),
                (u,n,p)->{throw new AssertionError("must stay offline");});
        assertEquals(expected,rc,err::toString);assertFalse((out.toString()+err).contains("secret"));
        return new ObjectMapper().readTree(out.toString());
    }
    @Test void gateOnlyNewFindingsAndPinSource()throws Exception{
        String sql="SELECT * FROM secret WHERE id=3";
        var report=run(sql,3,"--block","COL.001");
        assertTrue(report.at("/findings").toString().contains("COL.001"),report::toString);
        var file=dir.resolve("baseline.json");Files.writeString(file,report.toString());
        var next=run(sql,0,"--block","COL.001","--baseline",file.toString());
        assertEquals(0,next.path("newFindings").asInt(-1));
        run(sql.replace("3","4"),3,"--block","COL.001","--baseline",file.toString());
        run("SELECT 1; DELETE FROM secret",2);
        run("SELECT * FROM t",2,"--block","UNKNOWN");
    }
    @Test void controlFactsHaveSpansNoInventedSoarWarningOrSessionId()throws Exception{
        for(var line:Files.readAllLines(Path.of("benchmarks/business-sql/terminal-statement-controls.tsv"))){
            if(line.startsWith("#"))continue;
            String[] pair=line.split("\\t");
            var doc=run(pair[1],0);
            assertEquals(pair[0],doc.at("/control/family").asText(),line);
            assertTrue(doc.at("/control/span/end").asInt()>0);
            assertFalse(doc.path("control").toString().contains("123"));
            assertFalse(doc.path("executed").asBoolean(true));
        }
        assertEquals("QUERY",run("KILL QUERY 54",0).at("/control/target").asText());
        assertTrue(run("START TRANSACTION WITH CONSISTENT SNAPSHOT",0).at("/control/requestsSnapshot").asBoolean());
        assertTrue(run("ROLLBACK TO SAVEPOINT s",0).path("control").isMissingNode());
        assertTrue(run("KILL 18446744073709551616",0).path("control").isMissingNode());
    }

    @Test void batchControlFactsAreOptInAndNeverEchoTargetId()throws Exception{
        var batch=new WorkloadRewriteTest();batch.dir=dir;
        var result=batch.run("KILL QUERY 923456","--control-facts");
        assertEquals(0,result.exit(),result.err());
        var doc=batch.json.readTree(result.out());
        assertEquals("QUERY",doc.at("/items/0/control/target").asText());
        assertFalse(result.out().contains("923456"));
        assertTrue(batch.json.readTree(batch.run("KILL QUERY 923456").out()).at("/items/0/control").isMissingNode());
    }
}
