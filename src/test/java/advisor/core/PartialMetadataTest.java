package advisor.core;
import advisor.mysql.BorrowedConnectionTest.Fake;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PartialMetadataTest {
    @Test void deniedIndexesOnlySuppressOneTable() throws Exception {
        var f=new Fake();f.expectedSql="select * from t x join u y on x.id=y.id limit 10000,1";
        f.deniedIndexTable="u";
        var sdk=new MysqlAdvisor();
        var online=sdk.analyze(f.connection(),f.expectedSql,AnalyzeOptions.DEFAULT);
        assertEquals(1,online.indexCandidates().size());assertEquals("t",online.indexCandidates().getFirst().table());
        assertTrue(online.warnings().stream().anyMatch(w->w.contains("u") && w.contains("索引")));
        var offline=sdk.analyzeExplain(f.expectedSql,f.plan);
        assertEquals(online.findings(),offline.findings());assertTrue(offline.indexCandidates().isEmpty());
    }
}
