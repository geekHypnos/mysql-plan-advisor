package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.cli.WorkloadOnline.JSON;

class BusinessShapeCliTest {
    @TempDir Path dir;
    static final String SQL="SELECT a.id,c.id FROM orders a INNER JOIN tags b ON a.state=b.k INNER JOIN regions c ON b.region_id=c.id WHERE DATE(a.created_at)='2024-02-29'";
    JsonNode single(String sql,String family)throws Exception{
        var input=dir.resolve("test.sql");Files.writeString(input,sql);
        var out=new StringWriter();
        int rc=Main.run(new String[]{"compare","--sql-file",input.toString(),"--url","jdbc:mysql://localhost/clone",
                "--user","reader","--password-stdin","--isolated-readonly","--auto-optimize","--auto-shape",family,"--format","json"},
                new StringReader("x\n"),new PrintWriter(out,true),new PrintWriter(out,true),
                (u,n,p)->{throw new AssertionError("unexpected connection");});
        assertEquals(1,rc);assertFalse(out.toString().contains("2024-02-29"));
        return JSON.readTree(out.toString());
    }
    @Test void privateInputsNeverReachJdbcOrPublicOutput()throws Exception{
        var cli=new WorkloadOnlineCliTest();cli.dir=dir;
        for(var test:List.of(
                List.of("join3",SQL.replace("a.state","c.id"),"ALIAS_NOT_VISIBLE"),
                List.of("join3",SQL.replace("a.id","id"),"COLUMN_NOT_BOUND"),
                List.of("join3",SQL.replace("DATE(a","DATE(b"),"DATE_OWNER_UNPROVEN"),
                List.of("exists","SELECT a.id FROM orders a WHERE EXISTS (SELECT 1 FROM tags b WHERE b.k>b.region_id)","CORRELATION_UNSUPPORTED"),
                List.of("join3",SQL+" FOR UPDATE",""),List.of("join3",SQL+";;",""),
                List.of("join3",SQL+" /* private */",""),List.of("join3",SQL.replace("a.id","?"),""))){
            var calls=new ArrayList<String>();
            var batch=cli.run("compare",null,test.get(1),true,calls,null,"--auto-optimize","--auto-shape",test.get(0));
            assertEquals(0,batch.exit(),batch.err());assertTrue(calls.isEmpty());
            assertFalse(batch.report().toString().contains("2024-02-29"));
            for(var item:List.of(single(test.get(1),test.get(0)),batch.report().at("/items/0"))){
                if(!test.get(2).isEmpty())assertEquals(test.get(2),item.at("/verification/detailCode").asText(),item::toString);
                assertFalse(item.at("/optimization/decision/winner").isTextual());
            }
        }
    }
    @Test void everyBusinessFixtureRejectUsesTheStableCode()throws Exception{
        var cli=new WorkloadOnlineCliTest();cli.dir=dir;
        for(var line:Files.readAllLines(Path.of("benchmarks/business-sql/auto-optimize/business-v04.tsv"))){
            var v=line.split("\t");
            if(!"SOURCE_OUTSIDE_COMPARE_SHAPE".equals(v[3]))continue;
            var calls=new ArrayList<String>();
            var batch=cli.run("compare",null,v[2],true,calls,null,"--auto-optimize","--auto-shape",v[1]);
            assertTrue(calls.isEmpty(),v[0]);
            for(var item:List.of(batch.report().at("/items/0"),single(v[2],v[1])))
                assertEquals(v[3],item.at("/verification/reasonCode").asText(),v[0]);
        }
    }
    @Test void sameEvidenceAcrossEntrances()throws Exception{
        var analysis=BusinessShapeTest.control();
        var trials=AutomaticTrials.run(1,i->AutomaticTrialsTest.ok());
        var base=JSON.createObjectNode();base.putArray("findings");
        var single=AutomaticReport.planned(base,analysis,true);
        var batch=AutomaticReport.planned(base.put("checksum","AB"),analysis,true);
        for(var item:List.of(single,batch))AutomaticReport.measured(item,trials);
        for(String field:List.of("findings","optimization","_private","verification"))
            assertEquals(single.required(field),batch.required(field));
        assertEquals("NO_GAIN",single.at("/optimization/decision/status").asText());
    }
}
