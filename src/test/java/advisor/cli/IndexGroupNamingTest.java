package advisor.cli;

import advisor.core.IndexCandidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IndexGroupNamingTest {
    @Test void installedAndPendingNamesUseOneCatalogReadPerTable()throws Exception{
        var queries=new ArrayList<String>();
        var c=WorkloadCompareTest.proxy(Connection.class,(o,m,a)->{
            assertEquals("createStatement",m.getName());
            return WorkloadCompareTest.proxy(Statement.class,(s,method,args)->{
                if(method.getName().equals("close"))return null;
                assertEquals("executeQuery",method.getName());
                String q=(String)args[0];queries.add(q);
                if(q.equals("SHOW CREATE TABLE `db`.`t`"))return WorkloadCompareTest.row("t","CREATE TABLE t(a_b INT, a INT, b INT)");
                assertEquals("SHOW INDEX FROM `db`.`t`",q);
                boolean[] read={false};
                return WorkloadCompareTest.proxy(ResultSet.class,(r,op,v)->switch(op.getName()){
                    case "next"->{boolean more=!read[0];read[0]=true;yield more;}
                    case "getString"->{assertEquals("Key_name",v[0]);yield "IDX_A_B";}
                    case "close"->null;
                    default->throw new AssertionError(op);
                });
            });
        });
        var item=new ObjectMapper().createObjectNode();
        var first=new IndexCandidate("t",List.of("a_b"),"","");
        var second=new IndexCandidate("db.t",List.of("a","b"),"","");
        WorkloadIndexAdvice.catalog(item,c,"db",List.of(first,second,first),"idx_");
        var table=item.at("/catalogIndexAdvice/tables/0");
        assertEquals("ALTER TABLE `db`.`t` ADD INDEX `idx_a_b_2` (`a_b`), ADD INDEX `idx_a_b_3` (`a`, `b`)",
                table.path("combinedDdlPreview").asText(),item::toString);
        assertEquals(2,table.path("actions").size());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`","SHOW INDEX FROM `db`.`t`"),queries);
    }

    private static Connection groupedCatalog(List<String> reads,String failAt,SQLException error){
        return WorkloadCompareTest.proxy(Connection.class,(o,m,a)->{
            assertEquals("createStatement",m.getName());
            return WorkloadCompareTest.proxy(Statement.class,(s,op,args)->{
                if(op.getName().equals("close"))return null;
                assertEquals("executeQuery",op.getName());
                String q=(String)args[0];reads.add(q);
                if(q.equals(failAt))throw error;
                if(q.startsWith("SHOW CREATE TABLE "))return WorkloadCompareTest.row("t","CREATE TABLE t(a INT,b INT)");
                assertTrue(q.startsWith("SHOW INDEX FROM "));
                return WorkloadCompareTest.proxy(ResultSet.class,(r,meth,v)->switch(meth.getName()){
                    case "next"->false;case "close"->null;default->throw new AssertionError(meth);
                });
            });
        });
    }
    @Test void sameTableNameAcrossSchemasKeepsSeparateActionsOnLocalDenial()throws Exception{
        var reads=new ArrayList<String>();var item=new ObjectMapper().createObjectNode();
        var c=groupedCatalog(reads,"SHOW INDEX FROM `a`.`t`",new SQLException("private","42000",1142));
        var b=new IndexCandidate("b.t",List.of("b","a"),"","");
        WorkloadIndexAdvice.catalog(item,c,"b",List.of(b,new IndexCandidate("a.t",List.of("a"),"",""),
            new IndexCandidate("t",List.of("a","b"),"",""),b),"ix_");
        var stage=item.path("catalogIndexAdvice");var tables=stage.path("tables");
        assertEquals("PARTIAL",stage.path("reasonCode").asText());assertEquals(2,tables.size());
        assertEquals("a.t",tables.get(0).path("table").asText());assertEquals("IDX.001",tables.get(0).path("upstreamDisplayCode").asText());
        assertFalse(tables.get(0).has("combinedDdlPreview"));
        assertEquals("b.t",tables.get(1).path("table").asText());assertEquals("IDX.002",tables.get(1).path("upstreamDisplayCode").asText());
        assertEquals(2,tables.get(1).path("actions").size());
        assertEquals("ALTER TABLE `b`.`t` ADD INDEX `ix_b_a` (`b`, `a`), ADD INDEX `ix_a_b` (`a`, `b`)",tables.get(1).path("combinedDdlPreview").asText());
        assertFalse(item.toString().contains("private"));
    }
    @Test void brokenSessionDuringIdentityCheckStopsBeforeNextTable(){
        var reads=new ArrayList<String>();var first="SHOW CREATE TABLE `a`.`t`";
        var c=groupedCatalog(reads,first,new SQLTimeoutException("timeout"));
        assertThrows(SQLTimeoutException.class,()->WorkloadIndexAdvice.catalog(new ObjectMapper().createObjectNode(),c,"a",
            List.of(new IndexCandidate("t",List.of("a"),"",""),new IndexCandidate("b.t",List.of("b"),"","")),"ix_"));
        assertEquals(List.of(first),reads);
    }

    @Test void groupByQualifiedIdentityNotUpstreamConcatenation()throws Exception{
        var item=new ObjectMapper().createObjectNode();var reads=new ArrayList<String>();
        var input=List.of(new IndexCandidate("ab.c",List.of("k0"),"",""),
            new IndexCandidate("a.bc",List.of("k1"),"",""),new IndexCandidate("ab.c",List.of("k2"),"",""));
        WorkloadIndexAdvice.catalog(item,groupedCatalog(reads,"",null),"a",input,"ix_");
        var tables=item.at("/catalogIndexAdvice/tables");
        assertEquals(2,tables.size());assertEquals("a.bc",tables.get(0).path("table").asText());
        assertEquals("ALTER TABLE `a`.`bc` ADD INDEX `ix_k1` (`k1`)",tables.get(0).path("combinedDdlPreview").asText());
        assertEquals("ALTER TABLE `ab`.`c` ADD INDEX `ix_k0` (`k0`), ADD INDEX `ix_k2` (`k2`)",tables.get(1).path("combinedDdlPreview").asText());
        assertEquals(4,reads.size());
    }
}
