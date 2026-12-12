package advisor.core;

import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnionDisplayOrderTest {
    private static final Map<String,String> COLS=Map.of("a","int","b","int");
    private static final MetadataReader META=new MetadataReader(Map.of("t",COLS,"u",COLS),
            Map.of("t",List.of(),"u",List.of()),List.of());
    private static final AnalyzeOptions FIXED=AnalyzeOptions.DEFAULT.withFixedSortPolicy();
    private static final String QUERY="select a from t where a=1 union all select b from u where b=2";
    private static <T>T proxy(Class<T> type,InvocationHandler call){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},call));
    }
    private static Connection db(String... order){
        int[] i={-1};
        var rows=proxy(ResultSet.class,(o,m,a)->switch(m.getName()){
            case "next" -> ++i[0]<order.length;
            case "getString" -> order[i[0]].split("\\.")[((Integer)a[0])-1];
            case "close" -> null;
            default -> throw new AssertionError(m);
        });
        var stmt=proxy(PreparedStatement.class,(o,m,a)->switch(m.getName()){
            case "setString","close" -> null;
            case "executeQuery" -> rows;
            default -> throw new AssertionError(m);
        });
        return proxy(Connection.class,(o,m,a)->switch(m.getName()){
            case "getCatalog" -> "db";
            case "prepareStatement" -> {
                assertTrue(a[0].toString().contains("table_name IN (?,?) AND column_name IN (?,?)"));
                yield stmt;
            }
            default -> throw new AssertionError(m);
        });
    }
    private static AnalysisReport.FixedIndexView display(Connection db,String sql,AnalyzeOptions options)throws Exception{
        var facts=ColumnResolver.resolve(SelectGuard.parseForIndexHints(sql),META.columns());
        var advisor=IndexAdvisor.prepare(facts,META,options);
        var physical=advisor.candidates(options,Map.of(),0);
        var display=advisor.unionDisplay(db,facts,options);
        assertEquals(physical,advisor.candidates(options,Map.of(),0));
        assertEquals(Map.of("t",Set.of("a"),"u",Set.of("b")),advisor.filterColumns());
        return display;
    }
    @Test void lastObservedRowNotTableNameOrder()throws Exception{
        for(var last:List.of("u","t")){
            String first=last.equals("u")?"t":"u";
            var view=display(db("db."+first+".a","db."+first+".b","db."+last+".a","db."+last+".b"),QUERY,FIXED);
            assertEquals(1,view.keys().size());
            assertEquals(last,view.keys().getFirst().table());
            assertEquals(List.of("a","b"),view.keys().getFirst().columns());
            assertEquals(List.of("t","u"),view.displayBindings().stream().map(AnalysisReport.DisplayBinding::physicalTable).toList());
        }
    }
    @Test void qualifiedAndNativeDoNotLookup()throws Exception{
        assertNull(display(null,QUERY,AnalyzeOptions.DEFAULT));
        assertNull(display(null,QUERY.replace("where a","where t.a"),FIXED));
    }
    @Test void missingDuplicateForeignOrUnconfirmedRowsAreNotProof()throws Exception{
        for(var bad:List.of("x.t.a","db.t.A","db.u.a","db.v.a"))
            assertNull(display(db(bad,"db.u.a","db.t.b","db.u.b"),QUERY,FIXED));
        assertNull(display(db("db.t.a","db.u.a","db.t.b"),QUERY,FIXED));
        assertNull(display(proxy(Connection.class,(o,m,a)->{throw new SQLException("denied","42000",1142);}),QUERY,FIXED));
        assertThrows(SQLTimeoutException.class,()->display(proxy(Connection.class,(o,m,a)->{
            throw new SQLTimeoutException("expired","HYT00",1142);}),QUERY,FIXED));
    }
}
