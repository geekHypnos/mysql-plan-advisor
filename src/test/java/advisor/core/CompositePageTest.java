package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CompositePageTest {
    static final String SQL="SELECT o.id,o.payload FROM orders o ORDER BY o.created_seq DESC,o.tenant_id,o.id DESC LIMIT 1000,20";
    static final String PK="PRIMARY KEY(tenant_id,id)";
    static final String DDL="CREATE TABLE orders (tenant_id INT NOT NULL,id INT NOT NULL,created_seq INT NOT NULL,payload VARCHAR(32),"+PK+") ENGINE=InnoDB";
    private AutomaticShape parse(String sql){return AutomaticShape.parse(AutomaticShape.Kind.valueOf("page2"),sql);}
    private String issue(String sql,String ddl){
        var issue=parse(sql).definitionIssue(Map.of("orders",ddl));
        return issue==null?null:issue.name();
    }
    @Test void entireKeyRequired(){
        for(String key:List.of(PK,"UNIQUE KEY uk (id DESC,tenant_id)","UNIQUE KEY uk (id)"))
            assertNull(issue(SQL,DDL.replace(PK,key)));
        for(String sql:List.of(SQL.replace(",o.id DESC",""),SQL.replace(",o.tenant_id","")))
            assertEquals("ORDER_NOT_TOTAL",issue(sql,DDL));
        for(String index:List.of("KEY ix (tenant_id,id)","UNIQUE KEY uk (id(1))","UNIQUE KEY uk ((id+1))",
                "UNIQUE KEY x (id,payload), UNIQUE KEY y (tenant_id,payload)"))
            assertNotNull(issue(SQL,DDL.replace(PK,index)),index);
        assertEquals("ORDER_DOMAIN_UNPROVEN",issue(SQL,DDL.replace(PK,"UNIQUE KEY uk (tenant_id,id)").replace("tenant_id INT NOT NULL","tenant_id INT")));
        assertEquals("ORDER_DOMAIN_UNPROVEN",issue(SQL,DDL.replace("created_seq INT","created_seq DATE")));
        assertNotNull(issue(SQL,DDL.replace("VARCHAR(32)","VARCHAR(100)")));
    }
    @Test void closedSource(){
        for(String sql:List.of(SQL.replace("o.created_seq","o.ID"),SQL.replace("o.id","id"),SQL.replace("o.id DESC","id DESC"),
                SQL.replace("o.id DESC","YEAR(o.id)"),SQL.replace("orders","db.orders"),SQL.replace("SELECT","SELECT DISTINCT"),
                SQL+" FOR UPDATE",SQL+" /*x*/",SQL+"; SELECT 1",SQL.replace("o.id,","o.id AS x,")))
            assertThrows(IllegalArgumentException.class,()->parse(sql),sql);
        for(String alias:List.of("mpa_keys","mpa_row","MPA_SRC"))
            assertThrows(IllegalArgumentException.class,()->parse(SQL.replace("orders o ","orders "+alias+" ").replace("o.",alias+".")));
        assertEquals("PAGE_FILTER_UNSUPPORTED",assertThrows(AutomaticShape.Invalid.class,()->parse(SQL.replace("ORDER","WHERE o.id=3 ORDER"))).detailCode());
    }
    @Test void explicitBoundedLimit(){
        for(String limits:List.of("1000,1","10000000,10000","001000,0001"))
            assertTrue(parse(SQL.replace("1000,20",limits)).ordered());
        for(String limits:List.of("0,1","999,1","10000001,1","1000,0","1000,10001","18446744073709552616,1","1000,18446744073709551617","20 OFFSET 1000","20"))
            assertEquals("PAGE_LIMIT_OUT_OF_RANGE",assertThrows(AutomaticShape.Invalid.class,()->parse(SQL.replace("1000,20",limits))).detailCode(),limits);
    }
}
