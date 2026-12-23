package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GroupFilterTest {
    static final String HEAD="SELECT state, COUNT(*) FROM Drivers ";
    static final String TAIL="GROUP BY state HAVING state IN ('GA', 'TX') ORDER BY state";
    static final String DDL="CREATE TABLE Drivers (state varchar(8), col int, col1 tinyint) ENGINE=InnoDB";
    private AutomaticShape parse(String sql){return AutomaticShape.parse(AutomaticShape.Kind.groupFilter,sql);}
    @Test void originalWhereIsOneOperand(){
        for(String w:List.of("","WHERE col = 1 ","WHERE col = 1 OR col1 = 2 ")){
            var q=parse(HEAD+w+TAIL);
            assertTrue(q.ordered());
            assertNull(q.definitionIssue(Map.of("Drivers",DDL)));
            var mysql=DDL.replace("varchar(8)","varchar(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL");
            assertNull(q.definitionIssue(Map.of("Drivers",mysql)));
            assertNotNull(q.definitionIssue(Map.of("Drivers",mysql.replace("(8)","(65)"))));
            var f=new GroupFilter(q.query());
            String candidate=f.sql();
            assertEquals(HEAD+"WHERE "+(w.isEmpty()?"":"("+w.substring(6).strip()+") AND ")+
                    "state IN ('GA', 'TX') GROUP BY state ORDER BY state",candidate);
            assertNull(q.parseGenerated(candidate).ast().getHaving());
            for(String co:List.of("utf8mb4_bin","utf8mb4_0900_ai_ci","utf8mb4_0900_bin")){
                var md=new MetadataReader(Map.of("Drivers",Map.of("state","varchar")),Map.of(),List.of(),Map.of(),Map.of(),Map.of(),
                    Map.of("Drivers",Map.of("state",new MetadataReader.TextDomain("utf8mb4",co))),Map.of(),Map.of());
                assertEquals(co.equals("utf8mb4_0900_bin"),!f.build(md).choices().isEmpty());
            }
        }
        assertFalse(parse(HEAD+TAIL.split(" ORDER")[0]).ordered());
        assertNotNull(parse(HEAD+"WHERE col1 = 128 "+TAIL).definitionIssue(Map.of("Drivers",DDL)));
    }
    @Test void rejectAmbiguousOrPartial(){
        for(String s:List.of(TAIL+" DESC",TAIL+" LIMIT 2",TAIL+" ,col",TAIL.replace("ORDER BY state","ORDER BY 1"),
                TAIL.replace(" IN "," NOT IN "),TAIL.replace("'GA'","1"),TAIL.replace("HAVING state","HAVING col"),
                "WHERE col = 1 AND col1 = 2 "+TAIL,TAIL.replace("GROUP BY state","GROUP BY state WITH ROLLUP")))
            assertThrows(IllegalArgumentException.class,()->parse(HEAD+s),s);
    }
}
