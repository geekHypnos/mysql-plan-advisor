package advisor.core;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AutomaticShapeTest {
    static final String GROUP="SELECT state, COUNT(*) AS n FROM orders WHERE DATE(created_at)='2024-02-29' GROUP BY state";
    static final String COUNT="SELECT state, COUNT(id) AS n FROM orders GROUP BY state";
    static final String HAVING="SELECT state, COUNT(*) AS n FROM orders GROUP BY state HAVING state=1";
    static final String JOIN="SELECT a.id,b.k FROM orders a INNER JOIN tags b ON a.state=b.k WHERE DATE(a.created_at)='2024-02-29'";
    static final String SEMI="SELECT a.id FROM orders a WHERE a.state IN (SELECT b.k FROM tags b)";
    static final String PAGE="SELECT id,state FROM orders ORDER BY id DESC LIMIT 1000,10";
    static final String DDL="CREATE TABLE orders (id INT NOT NULL, state INT, created_at DATETIME, PRIMARY KEY (id)) ENGINE=InnoDB";
    static final String TAG="CREATE TABLE tags(k INT) ENGINE=InnoDB";
    private static AutomaticShape parse(String family,String sql){
        return AutomaticShape.parse(AutomaticShape.Kind.valueOf(family),sql);
    }
    @Test void positiveAndFamilyIsolation(){
        var controls=Map.of(GROUP,"group",COUNT,"group",HAVING,"group",JOIN,"join",SEMI,"semi",PAGE,"page");
        controls.forEach((sql,family)->{
            var shape=parse(family,sql);
            assertTrue(shape.proven(Map.of("orders",DDL,"tags",TAG)),sql);
            for(String different:List.of("group","join","semi","page"))
                if(!different.equals(family))assertThrows(IllegalArgumentException.class,()->parse(different,sql),sql);
            for(String suffix:List.of(" FOR UPDATE","; DELETE FROM orders",";;"," INTO OUTFILE 'x'"," /* comment */"))
                assertThrows(IllegalArgumentException.class,()->parse(family,sql+suffix),sql+suffix);
        });
    }
    @Test void groupingRejectsNullableCountAliasesAndAmbiguity(){
        assertFalse(parse("group",COUNT.replace("COUNT(id)","COUNT(state)")).proven(Map.of("orders",DDL)));
        for(String sql:List.of(COUNT.replace(" AS n",""),COUNT.replace("id)","DISTINCT id)"),HAVING.replace("AS n","AS state"),
                GROUP.replace("state,","id,"),HAVING.replace("state=1","n=1"),COUNT.replace("orders","orders LEFT JOIN tags ON orders.id=tags.k")))
            assertThrows(IllegalArgumentException.class,()->parse("group",sql),sql);
    }
    @Test void joinAndSemiNeverAdmitOuterAmbiguousOrCorrelated(){
        for(String sql:List.of(JOIN.replace("INNER","LEFT"),JOIN.replace("INNER","NATURAL"),
                JOIN.replace("ON a.state=b.k","USING(k)"),JOIN.replace("a.id","id"),JOIN.replace("b.k","c.k")))
            assertThrows(IllegalArgumentException.class,()->parse("join",sql),sql);
        for(String sql:List.of(SEMI.replace(" IN "," NOT IN "),SEMI.replace("b.k","a.state"),
                SEMI.replace("tags b","tags b WHERE b.k=a.state"),SEMI.replace("tags b","tags b LIMIT 1")))
            assertThrows(IllegalArgumentException.class,()->parse("semi",sql),sql);
        assertFalse(parse("semi",SEMI).proven(Map.of("orders",DDL,"tags",TAG.replace("INT","VARCHAR(20)"))));
    }
    @Test void paginationNeedsUniqueNonNullKeyAndBoundedPage(){
        assertFalse(parse("page",PAGE.replace("BY id","BY state")).proven(Map.of("orders",DDL)));
        assertFalse(parse("page",PAGE).proven(Map.of("orders",DDL.replace("PRIMARY KEY","KEY"))));
        for(String sql:List.of(PAGE.replace("1000,10","10"),PAGE.replace(",10",",10001"),PAGE.replace("id DESC","id,state"),
                PAGE.replace("id,state","id AS state"),PAGE.replace("id DESC","RAND()")))
            assertThrows(IllegalArgumentException.class,()->parse("page",sql),sql);
    }
    @Test void dateOwner(){
        assertEquals("orders",parse("join",JOIN).dateTable());
        assertNull(parse("semi",SEMI).dateTable());
    }
}
