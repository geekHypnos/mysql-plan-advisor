package advisor.cli;

import java.sql.*;
import java.math.BigDecimal;
import java.util.Set;
import com.fasterxml.jackson.databind.node.*;

/** Profiles the original warm-up already scheduled by compare; never executes SQL from a profile report. */
final class WorkloadProfiling {
    interface Work<T>{T run() throws SQLException;}
    record Result<T>(T value,ObjectNode observation){}
    private static ObjectNode status(String reason){
        return JsonNodeFactory.instance.objectNode().put("upstreamCode","PRO.001").put("source","originalWarmup").put("reasonCode",reason);
    }
    private static boolean unavailable(SQLException e)throws SQLException{
        advisor.core.TraditionalPlan.Capture.rethrowSessionFailure(e);
        return Set.of(1044,1064,1142,1193,1235,1289).contains(e.getErrorCode());}
    private static long history(Statement s,String sql,long after)throws SQLException{
        long id=0;
        try(var r=s.executeQuery("SHOW PROFILES")){
            while(r.next()){
                long n=r.getLong(1);
                if(n<=0)return -1; // JDBC also returns zero for a NULL integer.
                if(sql==null)id=Math.max(id,n);
                else if(n>after&&sql.equals(r.getString(3))){
                    if(id!=0)return 0;id=n;
                }
            }
        }
        return id;
    }
    static <T> Result<T> warmup(Statement s,String sql,Work<T> work)throws SQLException{
        try{s.execute("SET SESSION profiling=1");}
        catch(SQLException e){if(!unavailable(e))throw e;return new Result<>(work.run(),status("PROFILING_UNAVAILABLE"));}
        try{
            long before;
            try{before=history(s,null,0);}
            catch(SQLException e){if(!unavailable(e))throw e;return new Result<>(work.run(),status("PROFILE_HISTORY_UNAVAILABLE"));}
            if(before<0)return new Result<>(work.run(),status("PROFILE_HISTORY_UNAVAILABLE"));
            T value=work.run();
            try{
                long id=history(s,sql,before);
                if(id<=0)return new Result<>(value,status("PROFILE_QUERY_UNATTRIBUTED"));
                var report=status("CAPTURED");var stages=report.putArray("stages");
                try(var r=s.executeQuery("SHOW PROFILE FOR QUERY "+id)){
                    while(r.next()){
                        String name=r.getString(1);BigDecimal duration=r.getBigDecimal(2);
                        if(stages.size()>=256 || name==null||name.isBlank()||duration==null||duration.signum()<0)
                            return new Result<>(value,status("PROFILE_DATA_INCOMPLETE"));
                        stages.addObject().put("stage",name).put("seconds",duration);
                    }
                }
                return new Result<>(value,stages.isEmpty()?status("NO_PROFILE_STAGES"):report);
            }catch(SQLException e){if(!unavailable(e))throw e;return new Result<>(value,status("PROFILE_READ_UNAVAILABLE"));}
        }finally{s.execute("SET SESSION profiling=0");}
    }
}
