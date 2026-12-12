package advisor.cli;
import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;

class ObservationReplay {
    static final String SQL="SELECT id FROM t";
    static Object profile(String mode)throws Exception{
        int[] work={0},history={0};var log=new ArrayList<String>();
        var s=SessionReplay.proxy(Statement.class,(o,m,a)->{
            String cmd=(String)a[0];log.add(cmd);
            if(m.getName().equals("execute")){
                if(!cmd.equals("SET SESSION profiling=1")&&!cmd.equals("SET SESSION profiling=0"))throw new AssertionError(cmd);
                if(mode.equals("disabled"))throw new SQLException("private fixture","42000",1193);
                return false;
            }
            if(!m.getName().equals("executeQuery"))throw new AssertionError(m);
            var cols=new String[]{"id","seconds","query"};
            if(cmd.equals("SHOW PROFILES")){
                history[0]++;
                if(mode.equals("timeout"))throw new SQLException("private","HYT00");
                if(history[0]==1||mode.equals("stale"))return SessionReplay.rows(cols,new String[]{"2","0",SQL});
                return SessionReplay.rows(cols,new String[]{"2","0",SQL},new String[]{"3","0",SQL});
            }
            if(!cmd.equals("SHOW PROFILE FOR QUERY 3"))throw new AssertionError(cmd);
            return SessionReplay.rows(new String[]{"stage","seconds"},new String[]{"fixture stage","0.125"});
        });
        try{
            var r=WorkloadProfiling.warmup(s,SQL,()->++work[0]);
            if(r.value()!=1 || work[0]!=1)throw new AssertionError("work replayed");
            return r.observation();
        }catch(SQLTimeoutException expected){
            if(!mode.equals("timeout")||work[0]!=0)throw expected;
            return "TIMEOUT";
        }finally{
            if(!mode.equals("disabled")&&!log.getLast().equals("SET SESSION profiling=0"))throw new AssertionError(log);
        }
    }
    static Object trace(String mode)throws Exception{
        var query=new MysqlAdvisor().prepareAnalysis(SQL);String explain=query.ordinaryExplainSql();
        var commands=new ArrayDeque<>(List.of("SET SESSION optimizer_trace_max_mem_size=65536","SET SESSION optimizer_trace='enabled=on'",explain,
                "SELECT QUERY, TRACE, MISSING_BYTES_BEYOND_MAX_MEM_SIZE, INSUFFICIENT_PRIVILEGES FROM information_schema.OPTIMIZER_TRACE",
                "SET SESSION optimizer_trace='enabled=off'"));
        var c=SessionReplay.proxy(Connection.class,(o,m,a)->{
            if(!m.getName().equals("createStatement"))throw new AssertionError(m);
            return SessionReplay.proxy(Statement.class,(st,op,b)->{
                if(op.getName().equals("close")||op.getName().equals("setQueryTimeout"))return null;
                String cmd=(String)b[0];if(!commands.remove().equals(cmd))throw new AssertionError(cmd);
                if(op.getName().equals("execute"))return false;
                if(cmd.equals(explain))return SessionReplay.rows(new String[]{"plan"});
                int[] pos={0};return SessionReplay.proxy(ResultSet.class,(r,get,v)->switch(get.getName()){
                    case "next" -> pos[0]++==0;case "close" -> null;case "wasNull" -> false;
                    case "getLong" -> mode.equals("short")?17L:0L;case "getBoolean" -> mode.equals("denied");
                    case "getString" -> (int)v[0]==1?(mode.equals("stale")?"unrelated":explain):"private document";
                    default -> throw new AssertionError(get);
                });
            });
        });
        var row=new ObjectMapper().createObjectNode();WorkloadTrace.capture(c,query,row,true);
        if(!commands.isEmpty())throw new AssertionError(commands);
        if(row.at("/_private/optimizerTrace").isTextual()!=Set.of("ok","short").contains(mode))throw new AssertionError(row);
        return row.path("optimizerTrace");
    }
    public static void main(String[] args)throws Exception{
        var mapper=new ObjectMapper();var out=mapper.createObjectNode();
        for(String mode:List.of("ok","stale","disabled","timeout"))out.putObject("profile_"+mode).set("observation",mapper.valueToTree(profile(mode)));
        for(String mode:List.of("ok","stale","denied","short"))out.set("trace_"+mode,mapper.valueToTree(trace(mode)));
        System.out.println(out);
    }
}
