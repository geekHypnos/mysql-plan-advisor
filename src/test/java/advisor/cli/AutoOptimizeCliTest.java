package advisor.cli;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.io.*;
import java.util.*;

class AutoOptimizeCliTest {
    @TempDir Path dir;
    static final String QUERY="SELECT id FROM t WHERE DATE(d)='2024-02-29' AND (a=1 OR a=2)";
    @Test void offlineKeepsRankingDoesNotInventMetadataOrExecute()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        var output=cli.run(QUERY,"--auto-optimize");
        assertEquals(0,output.exit(),output.err());
        var r=cli.json.readTree(output.out());
        assertEquals("METADATA_REQUIRED",r.at("/items/0/optimization/decision/reasonCode").asText());
        assertEquals(1,r.at("/optimizationCoverage/importedTemplates").asInt());
        assertEquals(0,r.at("/optimizationCoverage/stages/generated/templates").asInt(-1));
        assertFalse(output.out().contains("2024-02-29"));
        assertEquals(2,cli.run(QUERY,"--auto-optimize","--soar-rewrite","or2in").exit());
        assertEquals(2,cli.run(QUERY,"--auto-optimize","--accept-soar-semantics","or2in").exit());
        assertEquals("NO_SAMPLE",cli.json.readTree(cli.run(null,"--auto-optimize").out())
                .at("/items/0/optimization/decision/reasonCode").asText());
    }
    @Test void oneAndBatchRejectBeforeOpeningConnection()throws Exception{
        for(String sql:List.of("DELETE FROM t",QUERY+"; SELECT 1",QUERY+";;",QUERY+" FOR UPDATE",
                QUERY.replace("a=1","a=?"),"SELECT SLEEP(1) FROM t",QUERY+" LIMIT 1")){
            var calls=new ArrayList<String>();
            var cli=new WorkloadOnlineCliTest();cli.dir=dir;
            var batch=cli.run("compare",null,sql,true,calls,null,"--auto-optimize");
            assertEquals(0,batch.exit(),batch.err());
            assertTrue(calls.isEmpty(),sql);
            assertEquals("NO_ELIGIBLE_CANDIDATE",batch.report().at("/items/0/optimization/decision/status").asText(),sql);
            var input=dir.resolve("input.sql");Files.writeString(input,sql);
            var out=new StringWriter();
            int rc=Main.run(new String[]{"compare","--sql-file",input.toString(),"--url","jdbc:mysql://localhost/clone",
                    "--user","reader","--password-stdin","--isolated-readonly","--auto-optimize","--format","json"},
                    new StringReader("x\n"),new PrintWriter(out,true),new PrintWriter(new StringWriter()),
                    (u,n,p)->{throw new AssertionError("unexpected connection");});
            assertEquals(1,rc);assertTrue(out.toString().contains("NO_ELIGIBLE_CANDIDATE"));
        }
    }
    @Test void missingAttestationIsNotExecutionPermission()throws Exception{
        var cli=new WorkloadOnlineCliTest();cli.dir=dir;
        var calls=new ArrayList<String>();
        var report=cli.run("compare",null,QUERY,false,calls,null,"--auto-optimize");
        assertEquals("SAMPLE_NOT_CONFIRMED",report.report().at("/items/0/optimization/decision/reasonCode").asText());
        assertTrue(calls.isEmpty());
    }

    @Test void textUsesTheSameDecisionAndNeverPrintsPrivateSql()throws Exception{
        var report=WorkloadOnline.JSON.createObjectNode();
        var item=report.putArray("items").addObject();
        item.putObject("_private").putArray("candidateSql").add("SELECT private_sentinel");
        var opt=item.putObject("optimization");
        opt.putObject("baseline").putArray("accessPlan");
        opt.putArray("candidates").addObject().put("id","C1");
        var trials=AutomaticTrials.run(1,i->new GroupedYearComparison.Result(AutomaticTrialsTest.ok().rows(),
                new GroupedYearComparison.Run(i==0?1000L:1L,i==0?5d:2d,null)));
        AutomaticReport.measured(item,trials);
        var output=new StringWriter();WorkloadCommand.print(report,new PrintWriter(output,true));
        String text=output.toString();
        assertTrue(text.contains(opt.at("/decision/status").asText()),text);
        assertTrue(text.contains("C1") && text.contains("-999") && text.contains("-3"),text);
        assertFalse(text.contains("private_sentinel"));
    }
    @Test void duplicatePrivateReportNeverOverwritesOrOpensJdbc()throws Exception{
        var cli=new WorkloadOnlineCliTest();cli.dir=dir;
        var calls=new ArrayList<String>();
        var file=dir.resolve("kept.json");Files.writeString(file,"unchanged");
        var result=cli.run("compare",null,QUERY,true,calls,file,"--auto-optimize");
        assertEquals(2,result.exit());assertTrue(calls.isEmpty());assertEquals("unchanged",Files.readString(file));
        assertFalse(result.err().contains("2024-02-29"));assertNull(result.report());
    }
}
