package advisor.mysql;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecursiveIndexComparisonTest {
    @Test void noEvidenceIsNotEmptyAdvice()throws Exception{
        var m=new ObjectMapper();var empty=m.readTree("{\"reasonCode\":\"NO_CATALOG_CANDIDATE\",\"tables\":[]}");
        var report=m.readTree("{\"fp\":{\"CLA.001\":{\"Item\":\"CLA.001\"}}}");
        assertEquals("MATCH",RecursiveIndexComparison.compare(report,empty).status());
        for(String bad:new String[]{"{}","{\"fp\":{}}","{\"fp\":{\"ERR.001\":{\"Item\":\"ERR.001\"}}}"})
            assertEquals("UNCOMPARABLE",RecursiveIndexComparison.compare(m.readTree(bad),empty).status());
        assertEquals("UNCOMPARABLE",RecursiveIndexComparison.compare(report,m.readTree("{}")).status());
        var refs=m.createObjectNode();refs.putObject("fp").putObject("IDX.001").put("Item","IDX.001").put("Case",
                "ALTER TABLE `sakila`.`t` ADD KEY `idx_A` (`A`, `b`(4)), add index `i` (`b`);");
        var diff=RecursiveIndexComparison.compare(refs,empty);
        assertEquals("MISMATCH",diff.status());assertEquals(2,diff.missing().size());
        assertEquals("`sakila`.`t` `idx_A` (`A`,`b`(4))",diff.missing().getFirst());
        assertThrows(IllegalArgumentException.class,()->RecursiveIndexComparison.keys("ALTER TABLE `sakila`.`t` ADD INDEX `i` (`a`), DROP INDEX `b`"));
    }
}
