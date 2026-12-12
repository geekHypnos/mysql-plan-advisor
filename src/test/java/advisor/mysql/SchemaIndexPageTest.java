package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static advisor.mysql.ExistingIndexReviewTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class SchemaIndexPageTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final List<String> queries=new ArrayList<>();
    final List<List<Object>> bindings=new ArrayList<>();
    int closedStatements,closedResults;
    String current="app";
    List<String> tables=List.of("A","a","needs`quote","shadow");
    boolean failList;String failingSql;SQLException failure;
    Connection connection(){
        return proxy(Connection.class,(c,m,a)->{
            if(m.getName().equals("prepareStatement")){
                String sql=(String)a[0];queries.add(sql);var args=new TreeMap<Integer,Object>();
                return proxy(PreparedStatement.class,(s,op,v)->switch(op.getName()){
                    case "setString","setInt"->{args.put((Integer)v[0],v[1]);yield null;}
                    case "executeQuery"->{
                        assertTrue(sql.contains("information_schema.tables") && sql.contains("BASE TABLE") && sql.contains("ORDER BY") && sql.endsWith("LIMIT ?"),sql);
                        var bound=List.copyOf(args.values());bindings.add(bound);
                        String after=bound.size()==3?null:(String)bound.get(2);
                        int limit=(int)bound.getLast();
                        yield rows(tables.stream().filter(t->after==null || t.compareTo(after)>0).limit(limit).toList(),failList);
                    }
                    case "close"->{closedStatements++;yield null;}
                    default->throw new AssertionError(op);
                });
            }
            assertEquals("createStatement",m.getName());
            return proxy(Statement.class,(s,op,v)->{
                if(op.getName().equals("close")){closedStatements++;return null;}
                assertEquals("executeQuery",op.getName());String sql=(String)v[0];queries.add(sql);
                if(sql.equals(failingSql))throw failure;
                if(sql.equals("SELECT DATABASE()"))return rows(Collections.singletonList(current),false);
                if(sql.startsWith("SHOW CREATE TABLE "))return rows(List.of(sql.endsWith(".`shadow`")?"CREATE TEMPORARY TABLE t(id int)":"CREATE TABLE t(id int)"),false);
                assertTrue(sql.startsWith("SHOW INDEX FROM "),sql);return rows(List.of(),false);
            });
        });
    }
    ResultSet rows(List<String> values,boolean fail){
        int[] row={-1};
        return proxy(ResultSet.class,(rs,m,a)->switch(m.getName()){
            case "next"->{if(fail && row[0]>=0)throw new SQLException("late list error");yield ++row[0]<values.size();}
            case "getString"->values.get(row[0]);
            case "close"->{closedResults++;yield null;}
            default->throw new AssertionError(m);
        });
    }
    @Test void pagesOnlyOneExplicitSchemaAndValidatesEachSessionObject()throws Exception{
        var c=connection();var first=sdk.reviewSchemaIndexes(c,"app",null,2);
        assertEquals(List.of("app.A","app.a"),first.tables().stream().map(ExistingIndexReport::table).toList());
        assertEquals("a",first.nextAfter());
        var next=sdk.reviewSchemaIndexes(c,"app",first.nextAfter(),2);
        assertEquals(List.of("app.needs`quote","app.shadow"),next.tables().stream().map(ExistingIndexReport::table).toList());
        assertNull(next.nextAfter());assertFalse(next.tables().getLast().warnings().isEmpty());
        assertEquals(List.of(List.of("app","app",3),List.of("app","app","a",3)),bindings);
        assertTrue(queries.contains("SHOW INDEX FROM `app`.`needs``quote`"));
        assertFalse(queries.contains("SHOW INDEX FROM `app`.`shadow`"));
        assertEquals(9,queries.size());assertEquals(queries.size(),closedStatements);assertEquals(queries.size(),closedResults);
    }
    @Test void defaultSchemaNeverMeansAllSchemasAndEmptyIsOnlyAVisibilityStatement()throws Exception{
        tables=List.of();var c=connection();var page=sdk.reviewSchemaIndexes(c,null,null,1);
        assertEquals("app",page.schema());assertNull(page.nextAfter());assertTrue(page.tables().isEmpty());
        assertFalse(page.warnings().isEmpty());assertEquals("SELECT DATABASE()",queries.getFirst());
        current=null;int before=queries.size();assertThrows(IllegalStateException.class,()->sdk.reviewSchemaIndexes(c,null,null,1));
        assertEquals(before+1,queries.size());
    }
    @Test void doesNotFollowAnonymousOrNonAdvancingCatalogRows(){
        for(var invalid:List.of(List.of("B","A"),List.of("A","A"),List.of("A",""))){
            tables=invalid;int before=queries.size();
            assertThrows(SQLException.class,()->sdk.reviewSchemaIndexes(connection(),"app",null,1));
            assertEquals(before+1,queries.size());
        }
    }
    @Test void localReadDenialMarksOnlyOneTableButTimeoutStopsThePage()throws Exception{
        tables=List.of("a","b");
        for(var stmt:List.of("SHOW CREATE TABLE","SHOW INDEX FROM")){
            failingSql=stmt+" `app`.`a`";failure=new SQLException("private","42000",1142);
            var page=sdk.reviewSchemaIndexes(connection(),"app",null,2);
            assertEquals(ExistingIndexReport.Status.INDEX_READ_FAILED,page.tables().getFirst().status());
            assertEquals("app.b",page.tables().getLast().table());
            assertFalse(page.tables().getFirst().warnings().toString().contains("private"));
            queries.clear();failure=new SQLTimeoutException("private");
            assertThrows(SQLTimeoutException.class,()->sdk.reviewSchemaIndexes(connection(),"app",null,2));
            assertEquals(failingSql,queries.getLast());queries.clear();
        }
    }
    @Test void exactPageBoundaryDoesNotRequireAnEmptyProbe()throws Exception{
        tables=List.of("two");
        var page=sdk.reviewSchemaIndexes(connection(),"app",null,1);
        assertNull(page.nextAfter());assertEquals(1,page.tables().size());
        assertEquals(1,bindings.size());
    }
    @Test void lateEnumerationFailureIsNotAnEmptyOrPartialLastPage(){
        failList=true;assertThrows(SQLException.class,()->sdk.reviewSchemaIndexes(connection(),"app",null,2));
        assertEquals(1,queries.size());assertEquals(1,closedResults);assertEquals(1,closedStatements);
    }
    @Test void badBoundsAndIdentifiersNeverTouchConnection(){
        for(int n:List.of(0,33))assertThrows(IllegalArgumentException.class,()->sdk.reviewSchemaIndexes(connection(),"app",null,n));
        for(String bad:List.of("","a".repeat(65),"x\u0000y")){
            assertThrows(IllegalArgumentException.class,()->sdk.reviewSchemaIndexes(connection(),bad,null,1));
            assertThrows(IllegalArgumentException.class,()->sdk.reviewSchemaIndexes(connection(),null,bad,1));
        }
        assertTrue(queries.isEmpty());
    }
}
