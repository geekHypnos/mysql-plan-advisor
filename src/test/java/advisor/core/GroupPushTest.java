package advisor.core;

import java.util.*;
import java.sql.*;
import java.lang.reflect.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GroupPushTest {
    static final String HEAD="SELECT o.tenant_id,o.state,COUNT(*) AS n,SUM(o.amount) AS total FROM orders o ";
    static final String GROUP="GROUP BY o.tenant_id,o.state";
    static final String BASE=HEAD+"WHERE o.active=1 "+GROUP+" HAVING o.tenant_id=7 AND COUNT(*)>=2";
    static final String DDL="CREATE TABLE orders (tenant_id INT,state INT,active INT,amount INT) ENGINE=InnoDB";
    static AutomaticShape parse(String sql){return AutomaticShape.parse(AutomaticShape.Kind.group2,sql);}
    static OptimizationCandidates options(String sql){
        var shape=parse(sql);
        var definitions=Map.of("orders",DDL);
        assertTrue(shape.proven(definitions));
        return shape.alternatives(null,new MetadataReader(Map.of(),Map.of(),List.of(),Map.of(),Map.of(),Map.of(),Map.of(),definitions,Map.of()),false);
    }
    static OptimizationCandidates.Choice choice(String sql){
        var options=options(sql);
        assertEquals(1,options.choices().size());
        return options.choices().getFirst();
    }
    @Test void exactEvidenceAndRetainedAggregate(){
        var c=choice(BASE);
        assertEquals(HEAD+"WHERE (o.active=1) AND (o.tenant_id=7) "+GROUP+" HAVING COUNT(*)>=2",c.sql());
        assertEquals(1,c.edits().size());
        var edit=c.edits().getFirst();
        assertEquals("GROUP_KEYS_HAVING_PUSH",edit.rule());
        assertEquals(0,edit.blockId());
        assertEquals("o.tenant_id=7",BASE.substring(edit.span().start(),edit.span().end()));
        assertThrows(IllegalArgumentException.class,()->AutomaticShape.parse(AutomaticShape.Kind.group,BASE));
        assertThrows(IllegalArgumentException.class,()->new MysqlAdvisor().prepareAnalysis(BASE));
    }
    @Test void noWhereNullableCountAndRepeatedTerms(){
        String head=HEAD.replace("COUNT(*)","COUNT(o.amount)");
        var c=choice(head+GROUP+" HAVING (o.state=1 AND o.TENANT_ID=7) AND o.state=01;");
        assertEquals(head+"WHERE (o.state=1) AND (o.TENANT_ID=7) "+GROUP+";",c.sql());
        assertEquals(3,c.edits().size());
    }
    @Test void redundantOrMixedFilters(){
        String sql=BASE.replace("o.active=1","o.tenant_id=007");
        var redundant=options(sql);
        assertTrue(redundant.choices().isEmpty());
        assertEquals("GROUP_FILTER_REDUNDANT",redundant.skips().getFirst().reasonCode());
        var mixed=choice(sql.replace(" AND COUNT"," AND o.state=3 AND COUNT"));
        assertEquals(HEAD+"WHERE (o.tenant_id=007) AND (o.state=3) "+GROUP+" HAVING COUNT(*)>=2",mixed.sql());
        assertEquals(2,mixed.edits().size());
    }
    @Test void contradictionsNeverBecomeTrials(){
        for(String sql:List.of(BASE.replace("active=1","tenant_id=8"),BASE.replace("o.active=1","o.state=7 AND o.state=8"),
                BASE.replace(" AND COUNT"," AND o.tenant_id=8 AND COUNT"))){
            var options=options(sql);
            assertTrue(options.choices().isEmpty());
            assertEquals(2,options.skips().size());
            assertNotEquals(options.skips().getFirst().span(),options.skips().getLast().span());
            for(var skip:options.skips()){
                assertEquals("GROUP_FILTER_CONFLICT",skip.reasonCode());
                assertTrue(sql.substring(skip.span().start(),skip.span().end()).matches("o[.](tenant_id|state)=[78]"));
            }
        }
    }
    @Test void rejectsUnsafeGrammar(){
        assertNotNull(parse(BASE));
        for(String sql:List.of(BASE.replace("=7","=-1"),BASE.replace("=7","='7'"),BASE.replace("=7","=18446744073709551616"),
                BASE.replace("o.tenant_id,o.state","o.tenant_id,o.state,o.active,o.amount"),BASE.replace(GROUP,"GROUP BY 1,2"),
                BASE.replace(" AND "," OR "),BASE.replace(GROUP,GROUP+" WITH ROLLUP"),BASE.replace("AS n","AS state"),
                BASE.replace("AS n","AS TOTAL"),BASE.replace("AS n","AS amount"),BASE.replace("AS n","n"),
                BASE.replace("o.tenant_id=7","o.amount=7"),BASE.replace("o.tenant_id=7","tenant_id=7"),
                BASE.replace("o.tenant_id=7","x.tenant_id=7"),BASE.replace("orders o","orders o JOIN orders x ON x.state=o.state"),
                BASE.replace("SUM(o.","SUM(DISTINCT o."),BASE.replace("SELECT ","SELECT DISTINCT "),BASE.replace("=7","=(SELECT 7)"),
                BASE.replace("COUNT(*) AS","COUNT(o.amount) AS"),BASE.replace("o.tenant_id=7 AND ",""),
                BASE.replace("COUNT(*)>=","n>="),BASE+" AND o.state=3 AND o.state=3 AND o.state=3",
                BASE.replace("o.active=1","o.active=1 AND o.active=1 AND o.active=1 AND o.active=1"),
                BASE+" ORDER BY o.state",BASE+" FOR UPDATE",BASE+" LIMIT 1",BASE+" /*x*/"))
            assertThrows(AutomaticShape.Invalid.class,()->parse(sql),sql);
    }
    @Test void domainAndLabelProof(){
        for(String ddl:List.of(DDL.replace("amount INT","amount FLOAT"),DDL.replace("state INT","state CHAR(3)"),
                DDL.replace("active INT","active DATETIME"),DDL.replace("amount INT","amount INT, n INT")))
            assertFalse(parse(BASE).proven(Map.of("orders",ddl)),ddl);
        for(var entry:Map.of("TINYINT","127","TINYINT UNSIGNED","255","INT","2147483647","BIGINT","9223372036854775807",
                "BIGINT UNSIGNED","18446744073709551615").entrySet()){
            var ddl=Map.of("orders",DDL.replace("tenant_id INT","tenant_id "+entry.getKey()));
            assertTrue(parse(BASE.replace("=7","="+entry.getValue())).proven(ddl));
            if(!entry.getKey().equals("BIGINT UNSIGNED"))
                assertFalse(parse(BASE.replace("=7","="+new java.math.BigInteger(entry.getValue()).add(java.math.BigInteger.ONE))).proven(ddl));
        }
    }
    private static <T> T proxy(Class<T> type,InvocationHandler handler){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},handler));
    }
    private static final String PLAN="{\"query_block\":{\"message\":\"test\"}}";
    private static Connection planning(List<String> calls){
        return proxy(Connection.class,(p,m,a)->switch(m.getName()){
            case "prepareStatement" -> throw new SQLException("dictionary unavailable");
            case "createStatement" -> proxy(Statement.class,(s,sm,sa)->{
                if(sm.getName().equals("close"))return null;
                String sql=(String)sa[0];calls.add(sql);
                boolean[] next={!sql.equals("SELECT 1 FROM `orders` LIMIT 0")};
                return proxy(ResultSet.class,(r,rm,ra)->switch(rm.getName()){
                    case "next" -> {boolean row=next[0];next[0]=false;yield row;}
                    case "getString" -> sql.startsWith("SHOW CREATE")?DDL:PLAN;
                    case "close" -> null;
                    default -> throw new AssertionError(rm);
                });
            });
            default -> throw new AssertionError(m);
        });
    }
    @Test void issueOnlyTheExactApprovedTargetAndClearOnFailure()throws Exception{
        var p=new MysqlAdvisor().prepareAutomatic(BASE,AnalyzeOptions.DEFAULT,AutomaticShape.Kind.group2);
        var calls=new ArrayList<String>();
        var connection=planning(calls);
        var never=proxy(Connection.class,(c,m,a)->{throw new AssertionError("unexpected JDBC "+m);});
        var analysis=p.inspectAutomatic(connection,false);
        var c=analysis.alternatives().choices().getFirst();
        String target=c.sql();
        for(String changed:List.of(target.replace(" HAVING COUNT(*)>=2",""),target.replace("SUM","COUNT"),
                target.replace("AS total","AS total2"),target.replace("=7","=8"),target.replace("o.active=1","o.state=1"))){
            assertThrows(IllegalArgumentException.class,()->p.explainGenerated(never,changed));
            p.inspectAutomatic(connection,false);
        }
        assertEquals(PLAN,p.explainGenerated(connection,target));
        assertEquals("EXPLAIN FORMAT=JSON "+target,calls.getLast());
        var finding=analysis.baseline().report().findings().stream().filter(f->f.code().equals("GROUP_KEYS_HAVING_PUSH")).findFirst().orElseThrow();
        assertEquals(c.edits().getFirst().span(),finding.evidence().getFirst().span());
        assertThrows(IllegalArgumentException.class,()->p.inspectAutomatic(proxy(Connection.class,(x,m,a)->{throw new SQLTimeoutException();}),false));
        assertThrows(IllegalArgumentException.class,()->p.explainGenerated(never,target));
    }
}
