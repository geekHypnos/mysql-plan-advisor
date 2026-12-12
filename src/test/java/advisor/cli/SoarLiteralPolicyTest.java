package advisor.cli;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SoarLiteralPolicyTest {
    @Test void fixedCallbackMatchesLiteralButNotQuotedIdentifierOrOrdinaryComment(){
        for(String text:List.of("CREATE TABLE t(`id` VARCHAR(8))","SELECT c /* id regexp */ FROM t","SELECT 1 # id text","SELECT 1 -- id text"))
            assertNull(SoarLiteralPolicy.match(text),text);
        for(String text:List.of("SELECT '🙂id varchar'","SELECT * FROM t WHERE orderid REGEXP 'x'","SELECT /*! id text */ 1")){
            var span=SoarLiteralPolicy.match(text);assertNotNull(span);assertTrue(text.substring(span.start(),span.end()).toLowerCase().startsWith("id "));
        }
        var text="CREATE TABLE t(id/*omitted*/ varchar(8))";var span=SoarLiteralPolicy.match(text);
        assertEquals("id/*omitted*/ varchar",text.substring(span.start(),span.end()));
    }
    @Test void nativeDirectMethodIsPreservedAsEvidenceButNotRegisteredFinding(){
        var item=new SoarRulePolicyTest().item("LIT.004","LIT.003");
        SoarLiteralPolicy.prepare(item,"SHOW DATABASES");SoarRulePolicy.apply(item,List.of());
        assertTrue(item.path("findings").isEmpty());assertEquals(2,item.path("suppressedFindings").size());
        item=new SoarRulePolicyTest().item();SoarLiteralPolicy.prepare(item,"SELECT 'id varchar'");SoarRulePolicy.apply(item,List.of("LIT.*"));
        assertTrue(item.path("findings").isEmpty());assertEquals("L3",item.at("/suppressedFindings/0/finding/severity").asText());
    }
}
