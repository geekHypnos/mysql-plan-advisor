package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnalyzeIT {
    @Test void analyzesAsSelectOnlyUser() throws Exception {
        try(var db=MysqlTestFixture.container("mysql:8.0.44").withDatabaseName("fixture").withUsername("setup").withPassword("fixturepassword")){
            db.start();
            try(var admin=DriverManager.getConnection(db.getJdbcUrl(),"root",db.getPassword()); var s=admin.createStatement()){
                s.execute("CREATE TABLE items(id INT PRIMARY KEY, label VARCHAR(20), payload INT, INDEX ix_label(label))");
                s.executeUpdate("INSERT INTO items VALUES (1,'one',1),(2,'two',2),(3,'three',3)");
                s.execute("ANALYZE TABLE items");
                s.execute("CREATE USER 'advisor'@'%' IDENTIFIED BY 'testreader'");
                s.execute("GRANT SELECT ON fixture.* TO 'advisor'@'%'");
            }
            try(var c=DriverManager.getConnection(db.getJdbcUrl(),"advisor","testreader")){
                var report=new MysqlAdvisor().analyze(c,"SELECT * FROM items WHERE payload=2",new AnalyzeOptions(1,10));
                assertTrue(report.warnings().isEmpty(),report.warnings().toString());
                assertTrue(report.findings().stream().flatMap(f->f.evidence().stream()).anyMatch(e->"items".equals(e.value()) && "root/table".equals(e.path())));
                assertEquals(java.util.List.of("payload"),report.indexCandidates().getFirst().columns());
                assertTrue(new MysqlAdvisor().analyze(c,"SELECT * FROM items WHERE label='two'",AnalyzeOptions.DEFAULT)
                    .indexCandidates().isEmpty(),"existing ix_label must suppress the candidate");
                var sdk=new MysqlAdvisor();
                for(String predicate:java.util.List.of("id IN (1,2)","label LIKE 'tw%'","id IS NULL")){
                    assertTrue(sdk.analyze(c,"SELECT * FROM items WHERE "+predicate,AnalyzeOptions.DEFAULT)
                        .indexCandidates().isEmpty(),predicate);
                }
                for(String predicate:java.util.List.of("payload BETWEEN 1 AND 2","payload IS NULL")){
                    assertEquals(java.util.List.of("payload"),sdk.analyze(c,"SELECT * FROM items WHERE "+predicate,
                        AnalyzeOptions.DEFAULT).indexCandidates().getFirst().columns(),predicate);
                }
                var runtime=new MysqlAdvisor().explainAnalyze(()->DriverManager.getConnection(
                    db.getJdbcUrl(),"advisor","testreader"),"SELECT * FROM items WHERE payload=2",VerifyOptions.DEFAULT);
                assertEquals(1d,runtime.plan().root().actualRowsPerLoop().orElseThrow());
                assertFalse(c.isClosed());
            }
        }
    }
}
