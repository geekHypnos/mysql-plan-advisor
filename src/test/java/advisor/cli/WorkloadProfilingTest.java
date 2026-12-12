package advisor.cli;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.sql.*;
import org.junit.jupiter.api.Test;

class WorkloadProfilingTest {
    ResultSet rows(Object[]... values){
        int[] pos={-1};return WorkloadCompareTest.proxy(ResultSet.class,(o,m,a)->switch(m.getName()){
            case "next" -> ++pos[0]<values.length;case "close" -> null;
            case "getLong" -> ((Number)values[pos[0]][(int)a[0]-1]).longValue();
            case "getString" -> values[pos[0]][(int)a[0]-1].toString();
            case "getBigDecimal" -> new java.math.BigDecimal(values[pos[0]][(int)a[0]-1].toString());
            default -> throw new AssertionError(m);
        });
    }
    @Test void transportFailureWinsOverOptionalFeatureErrno(){
        var st=WorkloadCompareTest.proxy(Statement.class,(o,m,a)->{
            assertEquals("SET SESSION profiling=1",a[0]);
            throw new SQLException("private detail","HYT00",1142);
        });
        assertThrows(SQLTimeoutException.class,()->WorkloadProfiling.warmup(st,"ORIGINAL",()->fail("must not run work")));
    }
    @Test void malformedBaselineCannotAttributeAnOlderEntry()throws Exception{
        var log=new ArrayList<String>();int[] reads={0};
        var st=WorkloadCompareTest.proxy(Statement.class,(o,m,a)->{
            String cmd=(String)a[0];log.add(cmd);
            if(m.getName().equals("execute"))return false;
            if(cmd.equals("SHOW PROFILES"))return rows(new Object[]{reads[0]++==0?0L:3L,0,"ORIGINAL"});
            return rows(new Object[]{"executing","0.25"});
        });
        var result=WorkloadProfiling.warmup(st,"ORIGINAL",()->{log.add("work");return 7;});
        assertEquals(7,result.value());assertEquals("PROFILE_HISTORY_UNAVAILABLE",result.observation().path("reasonCode").asText());
        assertEquals(List.of("SET SESSION profiling=1","SHOW PROFILES","work","SET SESSION profiling=0"),log);
    }
    @Test void ambiguousHistoryOrInvalidStageNeverPublishesPartialTimings()throws Exception{
        for(String code:List.of("PROFILE_QUERY_UNATTRIBUTED","PROFILE_DATA_INCOMPLETE","NO_PROFILE_STAGES")){
            var log=new ArrayList<String>();int[] history={0};
            var st=WorkloadCompareTest.proxy(Statement.class,(o,m,a)->{
                String cmd=(String)a[0];log.add(cmd);
                if(m.getName().equals("execute"))return false;
                if(cmd.equals("SHOW PROFILES")){
                    if(history[0]++==0)return rows();
                    if(code.equals("PROFILE_QUERY_UNATTRIBUTED"))return rows(new Object[]{1L,0,"Q"},new Object[]{2L,0,"Q"});
                    return rows(new Object[]{1L,0,"Q"});
                }
                assertEquals("SHOW PROFILE FOR QUERY 1",cmd);
                return code.equals("NO_PROFILE_STAGES")?rows():rows(new Object[]{"ok","0.2"},new Object[]{"invalid","-1"});
            });
            var result=WorkloadProfiling.warmup(st,"Q",()->{log.add("work");return 42;});
            assertEquals(42,result.value());assertEquals(1,Collections.frequency(log,"work"));
            assertEquals(code,result.observation().path("reasonCode").asText());assertFalse(result.observation().has("stages"));
            assertEquals("SET SESSION profiling=0",log.getLast());
            if(code.equals("PROFILE_QUERY_UNATTRIBUTED"))assertFalse(log.stream().anyMatch(cmd->cmd.startsWith("SHOW PROFILE FOR")));
        }
    }
    @Test void tiesToFreshExecutionAndNeverRerunsWork()throws Exception{
        for(boolean hasFresh:List.of(true,false)){
            var log=new ArrayList<String>();int[] history={0};
            Statement st=WorkloadCompareTest.proxy(Statement.class,(o,m,a)->{
                String cmd=(String)a[0];log.add(cmd);
                if(m.getName().equals("execute"))return false;
                assertEquals("executeQuery",m.getName());
                if(cmd.equals("SHOW PROFILES")){
                    if(history[0]++==0 || !hasFresh)return rows(new Object[]{3L,0,"ORIGINAL"});
                    return rows(new Object[]{3L,0,"ORIGINAL"},new Object[]{4L,0,"ORIGINAL"},new Object[]{5L,0,"metrics"});
                }
                assertEquals("SHOW PROFILE FOR QUERY 4",cmd);return rows(new Object[]{"executing","0.005"});
            });
            var report=WorkloadProfiling.warmup(st,"ORIGINAL",()->{log.add("single execution");return "ok";});
            assertEquals("ok",report.value());assertEquals(1,Collections.frequency(log,"single execution"));
            assertEquals("SET SESSION profiling=0",log.getLast());
            assertEquals(hasFresh?"CAPTURED":"PROFILE_QUERY_UNATTRIBUTED",report.observation().path("reasonCode").textValue());
            if(hasFresh)assertEquals(0.005,report.observation().at("/stages/0/seconds").asDouble());
        }
    }
}
