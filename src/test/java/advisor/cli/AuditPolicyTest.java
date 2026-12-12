package advisor.cli;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AuditPolicyTest {
    @TempDir Path dir;
    @Test void versionedDeclarativePolicyUsesEvidenceAndKeepsRulesLocal()throws Exception{
        var cli=new AuditGateTest();cli.dir=dir;
        String sql="SELECT * FROM secret";
        String raw="""
                {"version":1,"rules":[{"id":"LOCAL.STAR","all":["COL.001"],"block":true},
                                  {"id":"LOCAL.STOP","control":"KillStmt","block":false}]}
                """;
        Path config=Files.writeString(dir.resolve("policy.json"),raw);
        var report=cli.run(sql,3,"--policy",config.toString());
        assertTrue(report.toString().contains("LOCAL.STAR"));
        assertFalse(report.toString().contains("LOCAL.STOP"));
        var control=cli.run("KILL 1",0,"--policy",config.toString());
        assertTrue(control.toString().contains("LOCAL.STOP"));
        assertFalse(cli.run(sql,0).toString().contains("LOCAL.STAR"));
        for(String bad:java.util.List.of(raw.replace("COL.001","LOCAL.STOP"),raw.replace("true","true,\"exec\":\"secret\""),
                raw.replace("version\":1","version\":2"),raw.replace("LOCAL.STOP","LOCAL.STAR"))){
            Files.writeString(config,bad);
            cli.run(sql,2,"--policy",config.toString());
        }
    }
}
