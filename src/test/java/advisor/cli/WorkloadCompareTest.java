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
            case "getLong" -> {
                var n=(Number)cols[(int)a[0]-1];
                if(n instanceof java.math.BigInteger value && value.bitLength()>63)throw new SQLDataException("out of range","22003");
                yield n.longValue();
            }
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
    @Test void unsignedTimerOverflowPreservesEqualityButNotTiming()throws Exception{
        String sql=GroupedYearComparisonTest.SQL;
        var overflow=new java.math.BigInteger("18446743421012770616");
        var result=GroupedYearComparison.run(stmt(sql,row(sql,3L,overflow,12L),null),sql);
        assertEquals(1,result.bag().size());
        assertEquals(3L,result.run().rowsExamined());
        assertNull(result.run().serverMs());
        assertEquals("INCOMPLETE_COUNTERS",result.run().reasonCode());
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
    @Test void sharedCounterProvenanceAndPartialEvidence(){
        var ok=new GroupedYearComparison.Run(0L,1d,null);
        var partial=new GroupedYearComparison.Run(null,3d,"INCOMPLETE_COUNTERS");
        var before=new GroupedYearComparison.Side("private",List.of(),Map.of(),List.of(ok,ok),0d,1d);
        var after=new GroupedYearComparison.Side("private",List.of(),Map.of(),List.of(ok,partial),null,2d);
        var report=new GroupedYearComparison.Report(null,before,after,true,2,2,null,"计数不完整");
        var root=WorkloadOnline.JSON.createObjectNode();
        var item=WorkloadOnline.measure(root.putArray("items").addObject(),report,false);
        var m=item.required("measurement");
        var standalone=WorkloadOnline.JSON.valueToTree(report);
        assertEquals("performance_schema.events_statements_history",m.path("counterSource").asText());
        assertEquals("STATEMENT",m.path("counterScope").asText());
        assertEquals("ROWS_EXAMINED",m.at("/metrics/rowsExamined/column").asText());
        assertEquals("rows/statement",m.at("/metrics/rowsExamined/unit").asText());
        assertEquals("TIMER_WAIT",m.at("/metrics/serverMs/column").asText());
        assertEquals("ms/statement",m.at("/metrics/serverMs/unit").asText());
        assertEquals("ps",m.at("/metrics/serverMs/sourceUnit").asText());
        for(var key:List.of("counterSource","counterScope","metrics","warmupPairs","pairOrder"))
            assertEquals(m.required(key),standalone.required(key));
        assertEquals(m.at("/after/counters"),standalone.at("/optimized/counters"));
        assertEquals(2,m.at("/before/counters/rowsExaminedSamples").asInt());
        assertEquals(1,m.at("/after/counters/rowsExaminedSamples").asInt());
        assertEquals(2,m.at("/after/counters/serverMsSamples").asInt());
        assertEquals("PARTIAL",m.at("/after/counters/status").asText());
        assertTrue(m.at("/after/rowsExaminedMedian").isNull());
        assertTrue(m.at("/changeAfterMinusBefore/rowsExamined").isNull());
        assertTrue(m.path("measuredSpeedup").isNull());
        assertFalse(item.toString().contains("private"));
        var text=new java.io.StringWriter();WorkloadCommand.print(root,new java.io.PrintWriter(text));
        for(var word:List.of("ROWS_EXAMINED","TIMER_WAIT","INCOMPLETE_COUNTERS","1/2","交错"))
            assertTrue(text.toString().contains(word),word);
    }
    @Test void permissionLossIsNotTimeout()throws Exception{
        var sql=GroupedYearComparisonTest.SQL;
        var result=GroupedYearComparison.run(stmt(sql,null,new SQLException("denied","42000",1142)),sql);
        assertFalse(result.bag().isEmpty());assertEquals("COUNTERS_PERMISSION_DENIED",result.run().reasonCode());
        assertThrows(SQLTimeoutException.class,()->GroupedYearComparison.run(stmt(sql,null,new SQLTimeoutException()),sql));
    }
}
