package advisor.cli;

import advisor.core.MysqlAdvisor;
import com.fasterxml.jackson.databind.node.*;
import java.sql.*;

/** Only called with the admitted SELECT on a deadline-gated, owned connection. No input is executed. */
final class WorkloadTrace {
    private static ObjectNode status(ObjectNode item,String reason){
        if(item.get("_private") instanceof ObjectNode data)data.remove("optimizerTrace");
        return item.putObject("optimizerTrace").put("upstreamCode","TRA.001").put("reasonCode",reason);
    }
    static void record(ObjectNode item,String expected,String actual,String trace,long missing,boolean forbidden,boolean include){
        if(forbidden){status(item,"TRACE_PRIVILEGES_MISSING");return;}
        if(!expected.equals(actual)){status(item,"TRACE_QUERY_MISMATCH");return;}
        if(trace==null||trace.isBlank()||missing<0){status(item,"TRACE_DATA_UNAVAILABLE");return;}
        status(item,missing==0?"CAPTURED":"TRACE_TRUNCATED").put("missingBytes",missing).put("complete",missing==0);
        if(include)item.withObjectProperty("_private").put("optimizerTrace",trace);
    }
    static void capture(Connection c,MysqlAdvisor.PreparedAnalysis query,ObjectNode item,boolean include)throws SQLException{
        String explain=query.ordinaryExplainSql();
        try(var st=c.createStatement()){
            st.setQueryTimeout(5);
            st.execute("SET SESSION optimizer_trace_max_mem_size=65536");
            st.execute("SET SESSION optimizer_trace='enabled=on'");
            try{
                try(var plan=st.executeQuery(explain)){while(plan.next()){/* drain ordinary EXPLAIN only */}}
                try(var r=st.executeQuery("SELECT QUERY, TRACE, MISSING_BYTES_BEYOND_MAX_MEM_SIZE, INSUFFICIENT_PRIVILEGES FROM information_schema.OPTIMIZER_TRACE")){
                    if(!r.next()){status(item,"NO_TRACE_ROW");return;}
                    String observed=r.getString(1);long missing=r.getLong(3);
                    if(r.wasNull())missing=-1;
                    boolean denied=r.getBoolean(4);denied|=r.wasNull();
                    String trace=denied||!explain.equals(observed)?null:r.getString(2);
                    if(r.next()){status(item,"AMBIGUOUS_TRACE");return;}
                    record(item,explain,observed,trace,missing,denied,include);
                }
            }finally{
                try{st.execute("SET SESSION optimizer_trace='enabled=off'");}
                catch(SQLException cleanup){
                    advisor.core.TraditionalPlan.Capture.rethrowSessionFailure(cleanup);
                    throw new SQLNonTransientConnectionException("Trace session cleanup failed","08006",cleanup);
                }
            }
        }catch(SQLTimeoutException timeout){throw timeout;}
        catch(SQLException unavailable){advisor.core.TraditionalPlan.Capture.rethrowSessionFailure(unavailable);status(item,"TRACE_UNAVAILABLE");}
    }
}
