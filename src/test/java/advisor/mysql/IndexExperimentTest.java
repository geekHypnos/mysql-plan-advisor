package advisor.mysql;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IndexExperimentTest {
    @Test void fixedSuiteIncludesAllOriginalAliasCasesAndAnExistingKeyControl(){
        var suite=IndexExperimentIT.cases();
        assertEquals(14,suite.size());
        RecursiveCommonIndexIT.aliasControls().forEach((id,sql)->assertEquals(sql,suite.get(id).sql()));
        assertTrue(suite.get(213).indexes().isEmpty());
        assertTrue(suite.get(0).rewrite().contains("created_at <"));
        assertTrue(suite.get(0).indexes().contains("orders.created_at"));
    }
    @Test void noExternalNamesOrSql(){
        for(String key:List.of("orders.ab","orders.id","other.x","tickets.a;DROP","a.b.c","tickets.a, b","tickets.created_at"))
            assertThrows(IllegalArgumentException.class,()->IndexExperimentIT.installSql(key));
    }
}
