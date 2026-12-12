package advisor.core;

import static advisor.core.OptimizationDecision.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class OptimizationDecisionTest {
    static List<Sample> times(double ms,long rows){
        return Collections.nCopies(8,new Sample(rows,ms,null));
    }
    static Candidate c(String id,double ms){return new Candidate(id,times(ms,10),null);}
    static Decision vote(double base,Candidate... cs){return decide(times(base,10),List.of(cs));}
    @Test void bothThresholdsInclusive(){
        assertEquals("RECOMMENDED",vote(10,c("A",9)).status());
        assertEquals("NO_GAIN",vote(10,c("A",9.001)).status());
        assertEquals("NO_GAIN",vote(20,c("A",18.01)).status());
        assertEquals("NO_GAIN",vote(5,c("A",4.01)).status());
        assertEquals("NO_GAIN",vote(10,new Candidate("A",times(1,11),null)).status());
    }
    @Test void pairedWinsRequiredEvenIfMedianGreat(){
        for(int wins:List.of(5,6,7)){
            var data=new ArrayList<>(times(11,5));
            for(int i=0;i<wins;i++)data.set(i,new Sample(5L,2d,null));
            var d=vote(10,new Candidate("A",data,null));
            assertEquals(wins>=6?"RECOMMENDED":"NO_GAIN",d.status());
            assertEquals(wins,d.scores().getFirst().wins());
        }
    }
    @Test void stableRankingAndCloseTies(){
        for(var list:List.of(List.of(c("A",9.5),c("B",10)),List.of(c("B",10),c("A",9.5)))){
            assertEquals("A",decide(times(20,10),list).winner());
        }
        var d=vote(20,c("B",10),c("A",9.501),c("C",15));
        assertEquals("TIE",d.status());assertNull(d.winner());assertEquals(List.of("A","B"),d.leaders());
    }
    @Test void neverSelectsAPartialOrChangedResult(){
        assertEquals("NO_ELIGIBLE_CANDIDATE",vote(20).status());
        assertEquals("RESULT_MISMATCH",vote(20,new Candidate("A",times(2,10),"RESULT_MISMATCH")).status());
        assertEquals("INCONCLUSIVE",vote(0,c("A",1)).status());
        for(var bad:List.of(new Candidate("A",times(1,10).subList(0,7),null),
                new Candidate("A",times(0,10),null),new Candidate("A",List.of(),"TIMEOUT"),
                new Candidate("A",Collections.nCopies(8,new Sample(null,null,"COUNTERS_PERMISSION_DENIED")),null))){
            var d=vote(20,c("B",8),bad);
            assertEquals("INCONCLUSIVE",d.status());assertNull(d.winner());
        }
    }
}
