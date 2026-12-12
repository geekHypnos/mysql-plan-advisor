package advisor.cli;

import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FixedPositionTest {
    @TempDir Path dir;
    @Test void rawCallbackAnchorIsAdditionalAndPointsIntoOriginalExample()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        for(var test:List.of(
                List.of("LIT.001","SELECT '文', '192.0.306.12'","'192.0.306.12"),
                List.of("STA.001","SELECT * FROM t WHERE /* != */ city != 1","!="),
                List.of("ALT.003","ALTER TABLE t DROP COLUMN c","DROP COLUMN"),
                List.of("KEY.003","ALTER TABLE t ADD FOREIGN KEY(k) REFERENCES b(k)"," REFERENCES "),
                List.of("KEY.009","ALTER TABLE t ADD UNIQUE INDEX ix (k)","ADD UNIQUE "),
                List.of("KEY.009","CREATE UNIQUE INDEX ix ON t(k)","CREATE UNIQUE "))){
            var row=cli.json.readTree(cli.run(test.get(1),"--soar-rule-policy").out()).at("/items/0");
            var spans=new ArrayList<String>();
            for(var hit:row.path("findings"))if(test.get(0).equals(hit.path("code").asText())){
                assertTrue(hit.path("locations").size()>=2,hit::toString);
                for(var loc:hit.path("locations"))if("fixed_callback_text_anchor".equals(loc.path("metric").asText())){
                    int start=loc.at("/span/start").asInt(),end=loc.at("/span/end").asInt();
                    assertEquals("example.query",loc.path("source").asText());
                    assertEquals(test.get(1).lastIndexOf(test.get(2)),start);
                    spans.add(test.get(1).substring(start,end));
                }
            }
            assertTrue(spans.contains(test.get(2)),row::toString);
        }
        var noAnchor=cli.run("ALTER TABLE t ADD PRIMARY KEY(k)","--soar-rule-policy");
        assertFalse(noAnchor.out().contains("fixed_callback_text_anchor"));
        assertFalse(cli.run("ALTER TABLE t DROP COLUMN c").out().contains("fixed_callback_text_anchor"));
    }
}
