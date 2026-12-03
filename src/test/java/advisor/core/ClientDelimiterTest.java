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
    @Test void checksRawSuffixAndConfiguredTerminatorOnly(){
        assertFalse(sdk.reviewClientDelimiter("SHOW DATABASES;\n").isEmpty());
        assertTrue(sdk.reviewClientDelimiter("USE s//","//").isEmpty());
        assertFalse(sdk.reviewClientDelimiter("USE s;","//").isEmpty());
        for(String sql:new String[]{"SELECT 1","SHOW TABLES","SHOW DATABASES_EXTRA","SELECT 'USE s'"})
            assertTrue(sdk.reviewClientDelimiter(sql).isEmpty());
        assertThrows(IllegalArgumentException.class,()->sdk.reviewClientDelimiter("USE s",""));
    }
}
