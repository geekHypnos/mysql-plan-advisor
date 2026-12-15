package advisor.cli;

import static advisor.cli.GroupedYearComparison.*;
import java.sql.*;
import java.util.*;

/** Slot 0 is the source. Compare to its warmup bag, never retain candidate result rows. */
record AutomaticTrials(List<List<Integer>> order,List<List<Run>> runs,Map<Integer,String> failures,int rowCount) {
    interface Sample { Result read(int slot) throws SQLException; }

    static AutomaticTrials run(int count,Sample sample)throws SQLException{
        return run(count,sample,ignored->{});
    }
    static AutomaticTrials run(int count,Sample sample,java.util.function.Consumer<AutomaticTrials> progress)throws SQLException{
        if(count<1||count>3)throw new IllegalArgumentException("候选数量必须在 1–3 之间");
        var order=new ArrayList<List<Integer>>();
        var runs=new ArrayList<List<Run>>();
        var failures=new TreeMap<Integer,String>();
        for(int i=0;i<=count;i++)runs.add(new ArrayList<>());
        Rows baseline=null;
        AutomaticTrials snapshot=null;
        for(int round=0;round<=8 && failures.size()<count;round++){
            var slots=new ArrayList<Integer>();
            for(int position=0;position<4 && failures.size()<count;position++){
                int slot=round==0?position:((round-1)+(round>4?3-position:position))%4;
                if(slot>count||failures.containsKey(slot))continue;
                slots.add(slot);
                Result result;
                try{result=sample.read(slot);}
                catch(BudgetExceeded tooLarge){
                    if(slot==0)throw tooLarge;
                    failures.put(slot,"RESULT_BUDGET_EXCEEDED");continue;
                }catch(SQLWarning warning){
                    if(slot==0)throw warning;
                    failures.put(slot,"RESULT_WARNING");continue;
                }
                if(round==0 && slot==0)baseline=result.rows();
                if(!result.rows().equals(baseline)){
                    if(slot==0)throw new SQLException("基线结果发生变化，无法在同一快照比较。");
                    failures.put(slot,"RESULT_MISMATCH");
                }else if(round!=0)runs.get(slot).add(result.run());
            }
            order.add(List.copyOf(slots));
            snapshot=new AutomaticTrials(List.copyOf(order),runs.stream().map(List::copyOf).toList(),
                    Map.copyOf(failures),Objects.requireNonNull(baseline).count());
            progress.accept(snapshot);
        }
        return Objects.requireNonNull(snapshot);
    }
}
