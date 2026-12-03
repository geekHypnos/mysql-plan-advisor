package advisor.core;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EvidenceTest {
    final ObjectMapper mapper=new ObjectMapper();
    @Test void jsonPreservesScalarTypesAndLocation() {
        var n=mapper.valueToTree(Evidence.plan("root/table","filtered",10.5,"percent"));
        assertTrue(n.get("value").isNumber()); assertEquals("root/table",n.get("path").textValue());
        assertFalse(n.has("span")); assertTrue(mapper.valueToTree(Evidence.plan("root","using_filesort",false,"boolean")).get("value").isBoolean());
    }
    @Test void sqlEvidenceUsesOriginalUtf16Offsets(){
        var q=SelectGuard.parse("select '中文😀' from a where id=1");
        var span=q.span(q.ast().getWhere()); assertEquals(q.sql().indexOf("id=1"),span.start());
        assertEquals("id=1",q.sql().substring(span.start(),span.end()));
        var n=mapper.valueToTree(Evidence.sql(span,"predicate","id=1","sql"));
        assertFalse(n.has("path")); assertEquals(span.end(),n.at("/span/end").intValue());
    }
}
