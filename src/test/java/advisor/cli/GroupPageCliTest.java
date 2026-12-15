package advisor.cli;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.nio.file.*;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.cli.GroupedYearComparison.*;

class GroupPageCliTest {
    @Test void emptyResultIsNotGain()throws Exception{
        var trials=AutomaticTrials.run(1,i->new Result(new Rows(Map.of(),List.of(),0),new Run(1L,i==0?10d:1d,null)));
        var item=WorkloadOnline.JSON.createObjectNode();
        var opt=item.putObject("optimization");
        opt.putObject("baseline");opt.putArray("candidates").addObject().put("id","C1");
        AutomaticReport.measured(item,trials,true);
        assertEquals("EMPTY_RESULT",opt.at("/decision/reasonCode").asText());
        assertTrue(opt.at("/decision/winner").isNull());
        assertEquals(8,opt.at("/candidates/0/rounds").size());
    }
    @Test void conflictingPrivateOutputNeverConnects(@org.junit.jupiter.api.io.TempDir Path dir)throws Exception{
        for(var line:Files.readAllLines(Path.of("benchmarks/business-sql/auto-optimize/group-page-v05.tsv"))){
            var fields=line.split("\t");
            if(!Set.of("groups","offset1000").contains(fields[0]))continue;
            var file=Files.writeString(dir.resolve("query"),fields[2]);
            var out=new StringWriter();
            int rc=Main.run(new String[]{"compare","--sql-file",file.toString(),"--url","jdbc:mysql://localhost/clone",
                    "--user","reader","--password-stdin","--isolated-readonly","--auto-shape",fields[1],
                    "--format","json","--save-json",file.toString()},
                    new StringReader("x\n"),new PrintWriter(out,true),new PrintWriter(out,true),
                    (u,n,p)->{throw new AssertionError("unexpected connection");});
            assertNotEquals(0,rc);
            assertFalse(out.toString().contains(fields[2]));
            assertEquals(fields[2],Files.readString(file));
        }
    }
}
