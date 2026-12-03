package advisor.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OfflineReviewTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void projectionStarNotCountOrMultiplication(){
        assertEquals(java.util.List.of("FUN.002"),sdk.reviewSql("SELECT count(*),a*b FROM items WHERE id=1")
                .stream().map(Finding::code).toList());
        var findings=sdk.reviewSql("SELECT '🐱', i.* FROM items AS i WHERE id=1");
        assertEquals(1,findings.size());
        assertEquals("COL.001",findings.getFirst().code());
        var span=findings.getFirst().evidence().getFirst().span();
        assertEquals("i.*","SELECT '🐱', i.* FROM items AS i WHERE id=1".substring(span.start(),span.end()));
    }
    @Test void checksNestedBlocksAndExcludesDual(){
        assertTrue(sdk.reviewSql("SELECT 1 UNION ALL SELECT 2 FROM dual").isEmpty());
        var f=sdk.reviewSql("SELECT id FROM a WHERE id IN (SELECT id FROM b)");
        assertEquals(java.util.List.of("CLA.001","SUB.001"),f.stream().map(Finding::code).toList());
    }
    @Test void auditIsNotOnlinePermission(){
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline("SELECT 1 UNION ALL SELECT 2"));
        assertThrows(IllegalArgumentException.class,()->sdk.reviewSql("SELECT 1; SELECT 2"));
        assertThrows(IllegalArgumentException.class,()->sdk.reviewSql("DELETE FROM a"));
    }
}
