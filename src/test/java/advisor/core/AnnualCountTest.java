package advisor.core;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AnnualCountTest {
    static final String SQL="select count(order_id) from orders where year(placed) = 2017";
    static final String RANGE="(placed >= '2017-01-01' AND placed < '2018-01-01')";
    static AutomaticShape parse(String sql){return AutomaticShape.parse(AutomaticShape.Kind.yearCount,sql);}

    @Test void onlyAnnualScalarAndUnchangedProjection(){
        var shape=parse(SQL);
        String ddl="CREATE TABLE orders (order_id CHAR(32), placed DATETIME(6)) ENGINE=InnoDB";
        assertTrue(shape.proven(Map.of("orders",ddl)));
        assertTrue(shape.proven(Map.of("orders",ddl.replace("DATETIME(6)","DATE"))));
        for(String type:List.of("TEXT","VARCHAR(20)","TIMESTAMP","INT"))
            assertFalse(shape.proven(Map.of("orders",ddl.replace("DATETIME(6)",type))));
        assertFalse(shape.proven(Map.of("orders",ddl.replace("order_id","id"))));
        assertFalse(shape.proven(Map.of("orders",ddl.replace("DATETIME(6)","DATETIME GENERATED ALWAYS AS (NULL) STORED"))));
        String candidate=SQL.replace("year(placed) = 2017",RANGE);
        assertNotNull(shape.parseGenerated(candidate));
        assertNotNull(parse("  "+SQL+";\n").parseGenerated(candidate));
        for(var bad:List.of(candidate.replace("order_id","*"),candidate.replace("orders","other"),
                candidate.replace("2018","2019"),candidate.replace("< ","<= "),candidate.replace("placed","created"),
                candidate+" OR 1=1",SQL))
            assertThrows(IllegalArgumentException.class,()->shape.parseGenerated(bad),bad);
        assertThrows(IllegalArgumentException.class,()->AutomaticShape.parse(AutomaticShape.Kind.group,SQL));
        assertThrows(IllegalArgumentException.class,()->CheckedRowQuery.parseAutomatic(SQL));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseForAnalysis(SQL));
    }
    @Test void noBroaderGrammar(){
        for(String value:List.of("0999","9999","?","'2017'","2017 OR 1=1","2017 AND placed IS NOT NULL",
                "2017 HAVING count(*)>0","2017 LIMIT 1","2017 FOR UPDATE","2017; DELETE FROM orders"))
            assertThrows(IllegalArgumentException.class,()->parse(SQL.replace("2017",value)),value);
        for(String sql:List.of(SQL.replace("order_id","*"),SQL.replace("order_id","distinct order_id"),
                SQL.replace("count","sum"),SQL.replace("year","month"),SQL.replace("orders","db.orders"),
                SQL.replace("placed","x.placed"),SQL.replace("orders","orders join other on 1=1")))
            assertThrows(IllegalArgumentException.class,()->parse(sql),sql);
        for(int y:List.of(1000,2024,9998))assertNotNull(parse(SQL.replace("2017",String.valueOf(y))));
    }
}
