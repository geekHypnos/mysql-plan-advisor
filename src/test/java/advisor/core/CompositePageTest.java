package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CompositePageTest {
    static final String SQL="SELECT o.id,o.payload FROM orders o ORDER BY o.created_seq DESC,o.tenant_id,o.id DESC LIMIT 1000,20";
    static final String PK="PRIMARY KEY(tenant_id,id)";
    static final String DDL="CREATE TABLE orders (tenant_id INT NOT NULL,id INT NOT NULL,created_seq INT NOT NULL,payload VARCHAR(32),"+PK+") ENGINE=InnoDB";
    private AutomaticShape parse(String sql){return AutomaticShape.parse(AutomaticShape.Kind.page2,sql);}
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

    static final String COVER=DDL.replace(PK,PK+",KEY ix(created_seq DESC,tenant_id,id DESC,payload)");
    static final String PLAN="""
        {"query_block":{"ordering_operation":{"using_filesort":false,"table":{
           "table_name":"o","access_type":"index","key":"ix","using_index":true}}}}
        """;
    private advisor.mysql.BorrowedConnectionTest.Fake fixture(String ddl,String plan){
        var f=new advisor.mysql.BorrowedConnectionTest.Fake();
        f.expectedSql=SQL;
        f.pinSql="SELECT 1 FROM `orders` LIMIT 0";
        f.tableDefinition=ddl;
        f.plan=plan;
        return f;
    }
    private MysqlAdvisor.PreparedAnalysis prepare(){
        return new MysqlAdvisor().prepareAutomatic(SQL,AnalyzeOptions.DEFAULT,AutomaticShape.Kind.page2);
    }
    private OptimizationCandidates alternatives(String ddl,String plan)throws Exception{
        var f=fixture(ddl,plan);
        var result=prepare().inspectAutomatic(f.connection(),false);
        assertEquals(1,f.queries.stream().filter(sql->sql.startsWith("EXPLAIN")).count());
        return result.alternatives();
    }
    @Test void onlySkipExplicitCoveringOrder()throws Exception{
        var skip=alternatives(COVER,PLAN);
        assertTrue(skip.choices().isEmpty());
        assertEquals("ALREADY_COVERED",skip.skips().getFirst().reasonCode());
        for(String plan:List.of(PLAN.replace("\"key\":\"ix\"","\"possible_keys\":[\"ix\"]"),
                PLAN.replace(",\"using_index\":true",""),PLAN.replace("false","true"),
                PLAN.replace("\"using_filesort\":false,",""),PLAN.replace("\"o\"","\"other\""),
                PLAN.replace("true","false"),PLAN.replace("true","true,\"backward_index_scan\":\"bad\""),
                PLAN.replace("\"ordering_operation\":","\"nested_loop\":[{\"table\":{\"table_name\":\"o\"}}],\"ordering_operation\":"),PLAN.replace("\"ix\"","\"missing\"")))
            assertEquals(1,alternatives(COVER,plan).choices().size(),plan);
        for(String ddl:List.of(DDL,COVER.replace(",payload)",")"),COVER.replace("payload)","payload(12))"),
                COVER.replace("created_seq DESC","created_seq ASC")))
            assertEquals(1,alternatives(ddl,PLAN).choices().size(),ddl);
    }
    @Test void exactOneTimeTargetWithBothOrderings()throws Exception{
        var f=fixture(DDL,PLAN);
        var p=prepare();
        var choice=p.inspectAutomatic(f.connection(),false).alternatives().choices().getFirst();
        assertEquals("C1",choice.id());
        assertEquals(List.of("ORDER BY o.created_seq DESC,o.tenant_id,o.id DESC","LIMIT 1000,20"),
                choice.edits().stream().map(e->SQL.substring(e.span().start(),e.span().end())).toList());
        assertEquals("COMPOSITE_DEFERRED_PAGE",choice.edits().getFirst().rule());
        String target=choice.sql();
        assertEquals("SELECT mpa_row.id, mpa_row.payload FROM orders mpa_row INNER JOIN "+
                "(SELECT mpa_src.tenant_id, mpa_src.id FROM orders mpa_src ORDER BY mpa_src.created_seq DESC, mpa_src.tenant_id ASC, mpa_src.id DESC LIMIT 1000, 20) "+
                "mpa_keys ON mpa_row.tenant_id = mpa_keys.tenant_id AND mpa_row.id = mpa_keys.id "+
                "ORDER BY mpa_row.created_seq DESC, mpa_row.tenant_id ASC, mpa_row.id DESC",target);
        f.expectedSql=target;
        assertEquals(PLAN,p.explainGenerated(f.connection(),target));
        int calls=f.calls;
        for(String altered:List.of(target.replace(" AND mpa_row.id = mpa_keys.id",""),target.replace(" DESC"," ASC"),
                target.substring(0,target.lastIndexOf("ORDER BY")),target+" LIMIT 1000,20",target))
            assertThrows(IllegalArgumentException.class,()->p.explainGenerated(f.connection(),altered));
        assertEquals(calls,f.calls);
        f.expectedSql=SQL;
        p.inspectAutomatic(f.connection(),false);
        f.tableDefinition=DDL.replace(PK,"KEY ix(id)");
        assertThrows(IllegalArgumentException.class,()->p.inspectAutomatic(f.connection(),false));
        assertThrows(IllegalArgumentException.class,()->p.explainGenerated(f.connection(),target));
    }
    @Test void deterministicKeyPreference()throws Exception{
        String both=DDL.replace(PK,PK+", UNIQUE KEY z(tenant_id), UNIQUE KEY a(id)");
        assertTrue(alternatives(both,PLAN).choices().getFirst().sql().contains("(SELECT mpa_src.tenant_id, mpa_src.id FROM"));
        assertTrue(alternatives(both.replace(PK,"UNIQUE KEY x(tenant_id,id)"),PLAN).choices().getFirst().sql().contains("(SELECT mpa_src.id FROM"));
    }
}
