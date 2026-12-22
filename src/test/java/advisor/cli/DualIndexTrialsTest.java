package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static advisor.cli.AutomaticTrialsTest.ok;
import static advisor.cli.GroupedYearComparison.*;
import static advisor.cli.WorkloadOnline.JSON;
import static org.junit.jupiter.api.Assertions.*;

class DualIndexTrialsTest {
    static ObjectNode cells(int width){
        var cells=JSON.createObjectNode();
        for(String name:width==1?List.of("A","C"):List.of("A","B","C","D"))
            cells.putObject(name).put("selectedNewKey",name.compareTo("C")>=0);
        return cells;
    }
    @Test void balancedWithinEachSideNoScoringWarmup()throws SQLException{
        for(int width:List.of(1,2)){
            var t=new DualIndexTrials(120_000_000_000L,()->0);
            var calls=new StringBuilder();
            for(boolean reverse:List.of(false,true)){
                var order=cells(width);
                for(boolean indexed:List.of(reverse,!reverse))
                    t.measure(indexed,width,order,i->{
                        calls.append("ABCD".charAt((indexed?2:0)+i));
                        return ok();
                    });
                for(var cell:order){
                    assertEquals(8,cell.path("rounds").size());
                    assertEquals(4,cell.path("serverMsMedian").asDouble());
                    assertEquals(3,cell.path("resultRows").asInt());
                }
            }
            String a=width==1?"A".repeat(9):"AB"+"ABBA".repeat(4);
            String c=width==1?"C".repeat(9):"CD"+"CDDC".repeat(4);
            assertEquals(a+c+c+a,calls.toString());
            assertEquals(36*width,t.executions());
        }
    }
    @Test void stopOnFirstMismatchEvenInReverseOrder()throws SQLException{
        for(int fail:List.of(2,19,20,37,55)){
            var t=new DualIndexTrials(120_000_000_000L,()->0);
            var ex=assertThrows(DualIndexTrials.Rejected.class,()->{
                for(boolean indexed:List.of(false,true,true,false))
                    t.measure(indexed,2,cells(2),i->t.executions()!=fail?ok():
                        new Result(AutomaticTrialsTest.bag(1,"a",Types.VARCHAR),ok().run()));
            });
            assertEquals(fail,t.executions());
            assertEquals(fail==2||fail==20?"RESULT_MISMATCH":"SOURCE_RESULT_MISMATCH",ex.getMessage());
        }
    }
    @Test void budgetChargesRemainingObservationsBothOrdersAndReservesCleanup()throws SQLException{
        for(long seconds:List.of(120L,149L)){
            var clock=new AtomicLong();
            var t=new DualIndexTrials(seconds*1_000_000_000L,clock::get);
            AutomaticTrials.Sample sample=i->{clock.addAndGet(2_000_000_000L);return ok();};
            var order=cells(2);
            t.measure(false,2,order,sample);
            if(seconds==149)t.measure(true,2,order,sample);
            else {
                assertEquals("BUDGET_INSUFFICIENT",assertThrows(DualIndexTrials.Rejected.class,
                    ()->t.measure(true,2,order,sample)).getMessage());
                assertEquals(20,t.executions());
            }
        }
    }
    @Test void hardDeadlineAndCleanupReserveBlockBeforeFirstSample(){
        for(long left:List.of(0L,4_999_999_999L)){
            var t=new DualIndexTrials(left,()->0);
            var error=assertThrows(SQLException.class,()->t.measure(false,1,cells(1),i->ok()));
            if(left==0)assertInstanceOf(SQLTimeoutException.class,error);
            else assertEquals("BUDGET_INSUFFICIENT",error.getMessage());
            assertEquals(0,t.executions());
        }
    }
    @Test void warningsAndOverflowStopBeforeRewrite(){
        for(SQLException failure:List.of(new SQLWarning("private"),new BudgetExceeded())){
            var t=new DualIndexTrials(120_000_000_000L,()->0);
            var error=assertThrows(DualIndexTrials.Rejected.class,()->
                t.measure(false,2,cells(2),i->{throw failure;}));
            assertEquals(failure instanceof SQLWarning?"RESULT_WARNING":"RESULT_BUDGET_EXCEEDED",error.getMessage());
            assertEquals(1,t.executions());
        }
    }
    @Test void countersNotRetriedOrInvented()throws SQLException{
        var t=new DualIndexTrials(120_000_000_000L,()->0);
        var order=cells(1);
        t.measure(false,1,order,i->t.executions()==4?
            new Result(ok().rows(),new Run(null,null,"UNATTRIBUTED_COUNTERS")):ok());
        assertEquals(9,t.executions());
        assertEquals("UNATTRIBUTED_COUNTERS",order.at("/A/rounds/2/reasonCode").asText());
        assertFalse(order.at("/A/rounds/2/serverMs").isNumber());
        assertFalse(order.path("A").has("serverMsMedian"));
    }
}
