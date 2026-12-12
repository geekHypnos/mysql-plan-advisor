package advisor.cli;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FixedAlwaysTrueTest{
    @TempDir Path dir;
    @Test void neverPromotesAnUnfilteredWriteToAnOptimization()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        String sql="UPDATE t SET a=2 WHERE 1=1";
        var regular=cli.json.readTree(cli.run(sql,"--soar-rewrite","alwaystrue").out()).at("/items/0");
        assertTrue(regular.path("candidates").isEmpty());
        var priv=dir.resolve("write.json");
        var r=cli.run(sql,"--soar-rewrite","alwaystrue","--accept-soar-semantics","alwaystrue","--include-sql","--private-report",priv.toString());
        assertEquals(0,r.exit());var row=cli.json.readTree(priv.toFile()).at("/items/0");
        assertEquals("SEMANTICS_CHANGE_PREVIEW",row.at("/candidates/0/kind").asText());
        assertEquals("UPDATE t SET a=2",row.at("/_private/candidateSql/0").asText().strip());
        assertFalse(row.at("/candidates/0/executableDisplay").asBoolean(true));
        var rejected=cli.run(sql+" LIMIT 1","--soar-rewrite","alwaystrue","--accept-soar-semantics","alwaystrue");
        assertTrue(cli.json.readTree(rejected.out()).at("/items/0/candidates").isEmpty());
    }
    @Test void incompatibleModeIsOptInPrivateAndNeverRuns()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        String sql="SELECT count(col) FROM tbl WHERE 'private_text'='private_text' OR 2=3";
        var file=dir.resolve("preview.json");
        var run=cli.run(sql,"--soar-rewrite","alwaystrue","--accept-soar-semantics","alwaystrue","--include-sql","--private-report",file.toString());
        assertEquals(0,run.exit());assertFalse(run.out().contains("private_text"));
        var it=cli.json.readTree(file.toFile()).at("/items/0");
        assertEquals("SEMANTICS_CHANGE_PREVIEW",it.at("/candidates/0/kind").asText());
        assertEquals("OFFLINE_MODE",it.at("/verification/reasonCode").asText());
        assertTrue(it.at("/_private/candidateSql/0").asText().contains("2=3"));
        var online=new WorkloadOnlineCliTest();online.dir=dir;
        for(String mode:new String[]{"analyze","compare"}){
            var sent=new java.util.ArrayList<String>();
            var refused=online.run(mode,new advisor.mysql.BorrowedConnectionTest.Fake(),"SELECT a FROM t WHERE 1=1 OR a=2",
                    true,sent,null,"--soar-rewrite","alwaystrue","--accept-soar-semantics","alwaystrue");
            assertEquals(2,refused.exit());assertTrue(refused.err().contains("仅允许离线"));assertTrue(sent.isEmpty());
        }
        assertEquals(2,cli.run(sql,"--soar-rewrite","alwaystrue,delimiter","--accept-soar-semantics","alwaystrue").exit());
        assertFalse(cli.run(sql,"--soar-rewrite","alwaystrue").out().contains("SEMANTICS_CHANGE_PREVIEW"));
    }
}
