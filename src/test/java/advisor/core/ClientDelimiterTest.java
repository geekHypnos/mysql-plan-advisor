package advisor.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClientDelimiterTest {
    private final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void pinnedClientInputsAndSourceLocation(){
        for(String sql:new String[]{"use sakila\n select * from film","use sakila","show databases"}){
            var hit=sdk.reviewClientDelimiter(sql).getFirst();
            assertEquals("LIT.004",hit.code());
            var ev=hit.evidence().getFirst();
            assertEquals(sql.substring(ev.span().start(),ev.span().end()),ev.value());
            assertFalse(ev.value().toString().contains("sakila"));
        }
        assertTrue(sdk.reviewClientDelimiter("use sakila;").isEmpty());
    }
    @Test void matchesPinnedDirectCallbackOnRawText() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var fixture=java.nio.file.Path.of("benchmarks/business-sql/parity/direct/client-delimiter.jsonl");
        var cases=java.nio.file.Files.readAllLines(fixture);
        assertFalse(cases.isEmpty());
        for(var line:cases){
            var c=mapper.readTree(line);
            var hits=sdk.reviewClientDelimiter(c.get("sql").asText(),c.get("delimiter").asText());
            assertEquals(c.get("code").asText(),hits.isEmpty()?"OK":hits.getFirst().code(),line);
        }
    }
    @Test void checksRawSuffixAndConfiguredTerminatorOnly(){
        assertFalse(sdk.reviewClientDelimiter("SHOW DATABASES;\n").isEmpty());
        assertTrue(sdk.reviewClientDelimiter("USE s//","//").isEmpty());
        assertFalse(sdk.reviewClientDelimiter("USE s;","//").isEmpty());
        for(String sql:new String[]{"SELECT 1","SHOW TABLES","SELECT 'USE s'"})
            assertTrue(sdk.reviewClientDelimiter(sql).isEmpty());
        assertThrows(IllegalArgumentException.class,()->sdk.reviewClientDelimiter("USE s",""));
    }
}
