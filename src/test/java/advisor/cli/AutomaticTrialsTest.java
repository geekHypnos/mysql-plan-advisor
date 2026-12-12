package advisor.cli;

import static advisor.cli.GroupedYearComparison.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.sql.*;
import org.junit.jupiter.api.Test;

class AutomaticTrialsTest {
    static final List<String> NULL=Collections.singletonList(null);
    static Rows bag(int n,String label,int type){
        return new Rows(Map.of(NULL,n,List.of("x"),1),List.of(new ColumnShape(label,type,"VARCHAR",4,0,false)),n+1);
    }
    static Result ok(){return new Result(bag(2,"a",Types.VARCHAR),new Run(10L,4d,null));}
    @Test void balancedSlotsOriginalOncePerRoundWarmupNotScored()throws Exception{
        var calls=new AtomicInteger();
        var t=AutomaticTrials.run(3,i->{calls.incrementAndGet();return ok();});
        assertEquals(36,calls.get());
        assertEquals(9,t.order().size());
        for(int slot=0;slot<4;slot++){
            assertEquals(8,t.runs().get(slot).size());
            for(int position=0;position<4;position++){
                int hits=0;
                for(var round:t.order().subList(1,9))if(round.get(position)==slot)hits++;
                assertEquals(2,hits);
            }
        }
    }
    @Test void differencesDuringWarmupAndLaterEliminateOnlyThatCandidate()throws Exception{
        for(var bad:List.of(bag(1,"a",Types.VARCHAR),bag(2,"other",Types.VARCHAR),bag(2,"a",Types.CHAR))){
            for(int fail:List.of(1,3)){
                var count=new AtomicInteger();
                var t=AutomaticTrials.run(2,i->i==1&&count.incrementAndGet()==fail?new Result(bad,ok().run()):ok());
                assertEquals(fail,count.get());
                assertEquals("RESULT_MISMATCH",t.failures().get(1));
                assertEquals(8,t.runs().get(2).size());
                assertEquals(8,t.runs().get(0).size());
            }
        }
    }
    @Test void snapshotChangesAndTimeoutAreFatal() {
        var count=new AtomicInteger();
        assertThrows(SQLException.class,()->AutomaticTrials.run(1,i->i==0&&count.incrementAndGet()>1?
                new Result(bag(1,"a",Types.VARCHAR),ok().run()):ok()));
        assertThrows(SQLTimeoutException.class,()->AutomaticTrials.run(2,i->{if(i==1)throw new SQLTimeoutException();return ok();}));
        assertThrows(IllegalArgumentException.class,()->AutomaticTrials.run(4,i->ok()));
    }
    @Test void missingCountersAreNotZerosAndCandidateOverflowIsNotInequality()throws Exception{
        var t=AutomaticTrials.run(2,i->{
            if(i==1)throw new BudgetExceeded();
            return new Result(ok().rows(),new Run(null,null,"COUNTERS_PERMISSION_DENIED"));
        });
        assertEquals("RESULT_BUDGET_EXCEEDED",t.failures().get(1));
        assertNull(t.runs().get(2).getFirst().serverMs());
        assertThrows(BudgetExceeded.class,()->AutomaticTrials.run(1,i->{throw new BudgetExceeded();}));
    }

    @Test void timeoutLeavesOnlyCompletedRoundsAndNeverPublishesAWinner(){
        var snapshots=new ArrayList<AutomaticTrials>();
        var calls=new AtomicInteger();
        assertThrows(SQLTimeoutException.class,()->AutomaticTrials.run(1,i->{
            if(calls.incrementAndGet()==8)throw new SQLTimeoutException();return ok();
        },snapshots::add));
        assertEquals(3,snapshots.size());
        assertEquals(2,snapshots.getLast().runs().get(0).size());
        assertTrue(snapshots.getFirst().runs().get(0).isEmpty());
        var item=WorkloadOnline.JSON.createObjectNode();
        var opt=item.putObject("optimization");opt.putObject("baseline");
        opt.putArray("candidates").addObject().put("status","PENDING_VALIDATION").put("id","C1");
        AutomaticReport.partial(item,snapshots.getLast());
        AutomaticReport.decline(item,"TIMEOUT","timeout");
        assertEquals("INCONCLUSIVE",opt.at("/decision/status").asText());
        assertTrue(opt.at("/decision/winner").isMissingNode());
        assertEquals(2,opt.at("/candidates/0/rounds").size());
        assertFalse(opt.at("/candidates/0").has("equalResults"));
    }
}
