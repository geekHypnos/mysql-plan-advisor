package advisor.cli;

import com.fasterxml.jackson.databind.*;
import advisor.workload.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SlowLogTest {
    @TempDir Path dir;
    static String event(int n,String time,String sql){
        return "# Time: 2026-12-01T00:00:"+String.format("%02d",n)+"Z\n# User@Host: demo[demo] @ local []  Id: 1\n"+
                "# Query_time: "+time+" Lock_time: 0 Rows_sent: 1 Rows_examined: 100\nuse shop;\nSET timestamp=1796083200;\n"+sql+"\n";
    }
    JsonNode run(String log,int rc,String... opts)throws Exception{
        var file=dir.resolve("events.slow");Files.writeString(file,log);
        var args=new ArrayList<>(List.of("slowlog","--file",file.toString()));
        args.addAll(List.of(opts));
        var out=new StringWriter();var err=new StringWriter();
        int status=Main.run(args.toArray(String[]::new),new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),
                (u,n,p)->{throw new AssertionError("offline");});
        assertEquals(rc,status,err::toString);
        assertFalse((out.toString()+err).matches("(?s).*(secret|demo|shop|customer).*"));
        return new ObjectMapper().readTree(out.toString());
    }
    @Test void multilineAggregationAndPrivateDigestRoundTrip()throws Exception{
        String log=event(1,"1.200000","SELECT *\nFROM customer WHERE id=1 AND name='secret';")+
                event(2,"0.300001","select * from customer where id=2 AND name='x';")+
                event(3,"0.25","SELECT id FROM customer WHERE id=?;");
        var file=dir.resolve("private.json");
        var report=run(log,0,"--private-digest",file.toString());
        assertEquals(3,report.path("accepted").asInt());
        assertEquals(2,report.path("classes").size());
        assertEquals("1.500001",report.at("/classes/0/metrics/Query_time/sum").asText());
        assertEquals(1200,report.at("/classes/0/p95Ms").asDouble());
        assertEquals(1200,report.at("/classes/0/p99Ms").asDouble());
        assertEquals("PARAMETER_TEMPLATE",report.at("/classes/1/inputKind").asText());
        try(var in=Files.newInputStream(file)){
            var digest=PtDigestReader.read(in);
            assertEquals(2,digest.classes().size());
            var sample=digest.classes().getFirst();
            assertEquals(2,sample.calls());assertTrue(sample.sample().contains("secret"));
            assertFalse(sample.fingerprint().contains("secret"));assertNull(digest.classes().getLast().sample());
        }
        assertEquals("rw-------",java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        run(log,2,"--private-digest",file.toString());
        assertTrue(Files.readString(file).contains("secret"));
    }
    @Test void filterUsesClosedOpenTimeAndDistinctUnknownDimensions()throws Exception{
        String log=event(1,"1","select 1;")+event(2,"2","select 2;")+event(3,"3","select 3;")+
                event(2,"3","select 4;").replace("Id: 1","Id: 2").replace("use shop;\n","")+event(2,"4","select 5;").replace("demo","other");
        var report=run(log,0,"--from","2026-12-01T00:00:02Z","--until","2026-12-01T00:00:03Z","--user","demo","--schema","shop");
        assertEquals(1,report.path("accepted").asInt());
        assertEquals(3,report.path("filtered").asInt());
        assertEquals(1,report.at("/rejected/MISSING_DIMENSION").asInt());
        assertEquals(2000,report.at("/classes/0/meanMs").asDouble());
    }
    @Test void malformedRotatedAndOversizedRecordsCannotAbsorbNextStatement()throws Exception{
        var next=dir.resolve("next");Files.writeString(next,"or id=2;\n"+event(4,"0.4","select 4;"));
        var report=run(event(1,"bad","select 1;")+event(2,"1","select "+"x".repeat(70000)+";")+
                event(3,"0.1","select 3"),0,"--file",next.toString());
        assertEquals(1,report.path("accepted").asInt());
        for(String code:List.of("INVALID_DURATION","OVERSIZE","TRUNCATED","ORPHAN"))
            assertEquals(1,report.path("rejected").path(code).asInt(),code);
    }
    @Test void disallowExtraStatementsAndAvoidFalsePercentiles()throws Exception{
        var report=run(event(1,"1","select 1;select 2;")+event(2,"1","SELECT 'secret;';"),0);
        assertEquals(1,report.path("accepted").asInt());
        assertEquals(1,report.at("/rejected/MULTIPLE_STATEMENTS").asInt());
        assertEquals(1000,report.at("/classes/0/p99Ms").asDouble());
    }
    @Test void fixedCorpusPreservesTableCaseAndParameters()throws Exception{
        StringBuilder log=new StringBuilder();
        for(int i=1;i<=100;i++)
            log.append(event(i%60,String.valueOf(i),"select id FROM Customer where id="+i+";"));
        var report=run(log+event(1,"2","SELECT id FROM customer WHERE id=3;")+
            event(2,"1","SELECT id FROM Customer WHERE id=?;"),0);
        assertEquals(3,report.path("classes").size());
        var top=report.at("/classes/0");
        assertEquals(100,top.path("query_count").asLong());
        assertEquals("5050.000000",top.at("/metrics/Query_time/sum").asText());
        assertEquals(95000,top.path("p95Ms").asInt());
        assertEquals(99000,top.path("p99Ms").asInt());
        assertEquals("PARAMETER_TEMPLATE",report.at("/classes/2/inputKind").asText());
    }
    @Test void badTimestampDoesNotSwallowFollowingHeader()throws Exception{
        var report=run(event(1,"2","select 1;").replace("2026-12-01","bad")+
                event(2,"3","select 2;").replace("# Time: 2026-12-01T00:00:02Z\n",""),0);
        assertEquals(1,report.path("accepted").asInt());
        assertEquals(1,report.at("/rejected/INVALID_TIME").asInt());
    }

    private static String withoutDb(int i,String sql){
        return event(i,"0.2",sql).replace("use shop;\n","");
    }
    @Test void fileOmitsRepeatedUseAndEmitsQuit()throws Exception{
        var log=event(1,"0.3","SET SESSION long_query_time=0;")+
                withoutDb(2,"select * from customer where id=1;")+
                withoutDb(3,"select * from customer where id=2;")+
                withoutDb(4,"# administrator command: Quit;");
        var r=run(log,0,"--schema","shop","--from","2026-12-01T00:00:02Z");
        assertTrue(r.path("complete").asBoolean(),r::toString);
        assertEquals(2,r.path("accepted").asInt());
        assertEquals(1,r.path("filtered").asInt());
        assertEquals(1,r.path("administrative").asInt());
        assertEquals(2,r.path("inferredSchema").asInt());
        assertEquals(1,r.path("classes").size());
        assertEquals("0.400000",r.at("/classes/0/metrics/Query_time/sum").asText());
    }
    @Test void neverPropagateSchemaAcrossBoundaries()throws Exception{
        String first=event(1,"1","select 1;"),last=withoutDb(3,"select 3;");
        for(String broken:List.of(withoutDb(2,"# administrator command: Quit;"),
                withoutDb(2,"select 2;").replace("Id: 1","Id: 2"),
                withoutDb(2,"select 2;").replace("demo","other"),
                withoutDb(2,"select 2;").replace("Id: 1",""),
                withoutDb(2,"select 2;").replace("Query_time: 0.2","Query_time: bad"),
                withoutDb(2,"use other;"),withoutDb(2,"select 2"),withoutDb(2,"select 2;select 3;"))){
            var r=run(first+broken+last,0,"--schema","shop");
            assertEquals(1,r.path("accepted").asInt(),broken);
            assertTrue(r.at("/rejected/MISSING_DIMENSION").asInt()>0,broken);
        }
        var next=Files.writeString(dir.resolve("next.slow"),last);
        var rotated=run(first,0,"--file",next.toString(),"--schema","shop");
        assertEquals(1,rotated.at("/rejected/MISSING_DIMENSION").asInt());
    }
    @Test void explicitSchemaOverridesEarlierContextAndSeparatesFingerprints()throws Exception{
        var log=event(1,"1","select 1;")+event(2,"1","select 2;").replace("use shop;","use other;")+
                withoutDb(3,"select 3;");
        var r=run(log,0);
        assertEquals(2,r.path("classes").size());
        assertEquals(2,r.at("/classes/0/query_count").asInt());
        var only=run(log,0,"--schema","shop");
        assertEquals(1,only.path("accepted").asInt());
        assertEquals(2,only.path("filtered").asInt());
    }

    @Test void perconaHeadersStartANewRecordWithoutTimeOrHost()throws Exception{
        String header="# User: demo[demo]\n# Thread_id: 1 Schema: shop\n"+
                "# Query_time: 0.000899 Lock_time: 0 Rows_sent: 0 Rows_examined: 0\n"+
                "# No InnoDB statistics available for this query\n";
        var r=run(header+"SELECT 1 FROM customer;\n"+header.replace("id: 1","id: 2")+
                "SELECT 2 FROM customer;\n",0,"--schema","shop","--user","demo");
        assertTrue(r.path("complete").asBoolean(),r::toString);
        assertEquals(2,r.path("accepted").asInt());
        assertEquals("0.001798",r.at("/classes/0/metrics/Query_time/sum").asText());
        assertEquals(0,r.path("inferredSchema").asInt(-1));
    }
    @Test void threadHeaderDoesNotSplitExtraMetadataFromItsOwnQuery()throws Exception{
        var r=run("# Query_time: 1\n# Thread_id: 1 Schema: shop\nSELECT 1;\n"+
                "# Thread_id: 2 Schema: other\n# Query_time: 2\nSELECT 2;\n",0,"--schema","shop");
        assertTrue(r.path("complete").asBoolean(),r::toString);
        assertEquals(1,r.path("accepted").asInt());
        assertEquals(1,r.path("filtered").asInt());
    }
}
