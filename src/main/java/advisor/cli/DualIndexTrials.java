package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.util.List;
import java.util.function.LongSupplier;
import static advisor.cli.GroupedYearComparison.*;

/** One case, including the reverse order. Retain only the first typed result as reference. */
final class DualIndexTrials {
    static final class Rejected extends SQLException {
        Rejected(String code){super(code);}
    }
    private static final long CLEANUP_NS=5_000_000_000L;
    private static final int PER_ORDER=9;
    private final long deadline;
    private final LongSupplier clock;
    private final int[] counts=new int[4];
    private final long[] elapsed=new long[4];
    private Rows baseline;
    private int executions;
    private long dataCheckNs;

    DualIndexTrials(long deadline){this(deadline,System::nanoTime);}
    DualIndexTrials(long deadline,LongSupplier clock){
        this.deadline=deadline;
        this.clock=clock;
    }
    int executions(){return executions;}
    long dataCheckNs(){return dataCheckNs;}
    static ObjectNode decision(String layout,List<ObjectNode> orders){
        return IndexMatrix.dual(layout,orders);
    }

    void measure(Connection c,boolean indexed,List<String> queries,ObjectNode cells)throws SQLException{
        checkBudget();
        try(var s=c.createStatement()){
            s.setQueryTimeout(5);
            s.execute("SET SESSION sql_select_limit=10001");
            measure(indexed,queries.size(),cells,i->run(s,queries.get(i),r->{
                var rows=projectedRows(r);
                if(r.getWarnings()!=null||s.getWarnings()!=null)throw new SQLWarning();
                return rows;
            }));
        }
    }
    void measure(boolean indexed,int width,ObjectNode cells,AutomaticTrials.Sample sample)throws SQLException{
        if(width!=1&&width!=2)throw new IllegalArgumentException();
        int offset=indexed?2:0;
        for(int round=0;round<PER_ORDER;round++){
            int first=round==0?0:(round-1)%width;
            for(int position=0;position<width;position++){
                int slot=(first+position)%width;
                int index=offset+slot;
                var cell=(ObjectNode)cells.get("ABCD".substring(index,index+1));
                if(counts[index]>=2*PER_ORDER)throw new Rejected("EXECUTION_LIMIT");
                checkBudget();
                long start=clock.getAsLong();
                executions++;
                Result result;
                try{result=sample.read(slot);}
                catch(BudgetExceeded e){throw new Rejected("RESULT_BUDGET_EXCEEDED");}
                catch(SQLWarning e){throw new Rejected("RESULT_WARNING");}
                long comparing=clock.getAsLong();
                if(baseline==null&&index==0)baseline=result.rows();
                boolean equal=result.rows().equals(baseline);
                long end=clock.getAsLong();
                dataCheckNs+=end-comparing;
                counts[index]++;
                elapsed[index]+=end-start;
                if(!equal)throw new Rejected(slot==0?"SOURCE_RESULT_MISMATCH":"RESULT_MISMATCH");
                if(round==0){
                    cell.put("resultRows",result.rows().count()).putArray("rounds");
                }else{
                    var run=result.run();
                    var row=cell.withArray("rounds").addObject();
                    row.put("serverMs",run.serverMs()).put("rowsExamined",run.rowsExamined());
                    if(run.reasonCode()!=null)row.put("reasonCode",run.reasonCode());
                    if(round==PER_ORDER-1)IndexMatrix.summarize(cell);
                }
                checkBudget();
            }
        }
    }

    // Lower bound from observed cells only. No probing or imputing unseen cells.
    private void checkBudget()throws SQLException{
        long left=deadline-clock.getAsLong();
        if(left<=0)throw new SQLTimeoutException();
        double needed=CLEANUP_NS;
        for(int i=0;i<counts.length;i++){
            if(counts[i]>0)needed+=(double)elapsed[i]*(2*PER_ORDER-counts[i])/counts[i];
        }
        if(needed>left)throw new Rejected("BUDGET_INSUFFICIENT");
    }
}
