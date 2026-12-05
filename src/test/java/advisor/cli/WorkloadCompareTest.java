package advisor.cli;

import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadCompareTest {
    static <T>T proxy(Class<T> type,InvocationHandler handler){return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler));}
    static ResultSet row(Object... cols){
        boolean[] sent={false};
        return proxy(ResultSet.class,(o,m,a)->switch(m.getName()){
            case "close" -> null;
            case "next" -> {boolean next=!sent[0];sent[0]=true;yield next;}
            case "getString","getObject","getBytes" -> cols[(int)a[0]-1];
            case "getLong" -> ((Number)cols[(int)a[0]-1]).longValue();
            default -> throw new AssertionError(m);
        });
    }
    static Statement stmt(String expected,ResultSet counters,SQLException fault){
        return proxy(Statement.class,(o,m,a)->{
            assertEquals("executeQuery",m.getName());
            if(expected.equals(a[0]))return row(null,"3");
            assertTrue(((String)a[0]).contains("events_statements_history"));
            if(fault!=null)throw fault;
            if(((String)a[0]).startsWith("SELECT COALESCE(MAX(EVENT_ID)"))return row(10L);
            return counters;
        });
    }
    @Test void keepBagAndOnlyAttributableMetrics() throws Exception{
        String sql=GroupedYearComparisonTest.SQL;
        var noRows=GroupedYearComparison.run(stmt(sql,row(sql,null,9000000000L,12L),null),sql);
        assertEquals(1,noRows.bag().size());assertNull(noRows.run().rowsExamined());
        assertEquals(9.0,noRows.run().serverMs());assertNotNull(noRows.run().reasonCode());
        var zero=GroupedYearComparison.run(stmt(sql,row(sql,0L,9000000000L,12L),null),sql);
        assertEquals(0L,zero.run().rowsExamined());assertNull(zero.run().reasonCode());
        var stale=GroupedYearComparison.run(stmt(sql,row("different",500L,9000000000L,12L),null),sql);
        assertNull(stale.run().rowsExamined());assertNull(stale.run().serverMs());assertFalse(stale.bag().isEmpty());
    }
    @Test void earlierExecutionOfSameSqlCannotSupplyThisRoundsCounters() throws Exception{
        String sql=GroupedYearComparisonTest.SQL;
        for(long old:new long[]{9,10}){
            var got=GroupedYearComparison.run(stmt(sql,row(sql,500L,9000000000L,old),null),sql);
            assertEquals("UNATTRIBUTED_COUNTERS",got.run().reasonCode());assertNull(got.run().rowsExamined());
            assertNull(got.run().serverMs());assertFalse(got.bag().isEmpty());
        }
    }
    @Test void mismatchCannotBeRecommendedAndZeroBaselineHasNoPercentage(){
        var before=new GroupedYearComparison.Side("original",List.of(),Map.of(),List.of(),0d,2d);
        var after=new GroupedYearComparison.Side("candidate",List.of(),Map.of(),List.of(),4d,3d);
        var mismatch=new GroupedYearComparison.Report(null,before,after,false,2,8,null,"结果不一致，不要采用改写。");
        var node=WorkloadOnline.measure(WorkloadOnline.JSON.createObjectNode(),mismatch,false);
        assertEquals("RESULT_MISMATCH",node.at("/verification/reasonCode").asText());
        assertTrue(node.at("/measurement/measuredSpeedup").isNull());
        assertEquals(4,node.at("/measurement/changeAfterMinusBefore/rowsExamined").asInt());
        assertTrue(node.at("/measurement/changeAfterMinusBefore/rowsExaminedPct").isNull());
        assertEquals(50,node.at("/measurement/changeAfterMinusBefore/serverMsPct").asInt());
        var report=WorkloadOnline.JSON.createObjectNode();report.putArray("items").add(node);
        var text=new java.io.StringWriter();WorkloadCommand.print(report,new java.io.PrintWriter(text));
        assertTrue(text.toString().contains("结果多重集不一致"));assertTrue(text.toString().contains("检查行数 4.0 行（比例未知）"));
        assertTrue(text.toString().contains("耗时 1.0 ms（50.0%）"));
    }
    @Test void permissionLossIsNotTimeout()throws Exception{
        var sql=GroupedYearComparisonTest.SQL;
        var result=GroupedYearComparison.run(stmt(sql,null,new SQLException("denied","42000",1142)),sql);
        assertFalse(result.bag().isEmpty());assertEquals("COUNTERS_UNAVAILABLE",result.run().reasonCode());
        assertThrows(SQLTimeoutException.class,()->GroupedYearComparison.run(stmt(sql,null,new SQLTimeoutException()),sql));
    }
}
