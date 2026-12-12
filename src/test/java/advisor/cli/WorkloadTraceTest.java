package advisor.cli;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
class WorkloadTraceTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void captureChecksExactlyOneRowFromItsOwnExplain()throws Exception{
        var query=new advisor.core.MysqlAdvisor().prepareAnalysis("SELECT id FROM t");
        for(String reason:java.util.List.of("CAPTURED","TRACE_TRUNCATED","NO_TRACE_ROW","AMBIGUOUS_TRACE","TRACE_QUERY_MISMATCH","TRACE_PRIVILEGES_MISSING")){
            var expected=new java.util.ArrayDeque<>(java.util.List.of("SET SESSION optimizer_trace_max_mem_size=65536",
                    "SET SESSION optimizer_trace='enabled=on'",query.ordinaryExplainSql(),
                    "SELECT QUERY, TRACE, MISSING_BYTES_BEYOND_MAX_MEM_SIZE, INSUFFICIENT_PRIVILEGES FROM information_schema.OPTIMIZER_TRACE",
                    "SET SESSION optimizer_trace='enabled=off'"));
            var st=WorkloadCompareTest.proxy(java.sql.Statement.class,(o,m,a)->{
                if(m.getName().equals("close") || m.getName().equals("setQueryTimeout"))return null;
                String sql=(String)a[0];assertEquals(expected.remove(),sql);
                if(m.getName().equals("execute"))return false;
                boolean plan=sql.equals(query.ordinaryExplainSql());int[] cursor={0};
                return WorkloadCompareTest.proxy(java.sql.ResultSet.class,(r,op,args)->switch(op.getName()){
                    case "close" -> null;
                    case "next" -> ++cursor[0]<=(plan || reason.equals("NO_TRACE_ROW")?0:reason.equals("AMBIGUOUS_TRACE")?2:1);
                    case "wasNull" -> false;
                    case "getBoolean" -> reason.equals("TRACE_PRIVILEGES_MISSING");
                    case "getLong" -> reason.equals("TRACE_TRUNCATED")?12L:0L;
                    case "getString" -> (int)args[0]==1?(reason.equals("TRACE_QUERY_MISMATCH")?"older":query.ordinaryExplainSql()):"PRIVATE_TRACE";
                    default -> throw new AssertionError(op);
                });
            });
            var c=WorkloadCompareTest.proxy(java.sql.Connection.class,(o,m,a)->{assertEquals("createStatement",m.getName());return st;});
            var row=json.createObjectNode();WorkloadTrace.capture(c,query,row,true);
            assertTrue(expected.isEmpty());assertEquals(reason,row.at("/optimizerTrace/reasonCode").asText());
            assertEquals(reason.equals("CAPTURED")||reason.equals("TRACE_TRUNCATED"),row.at("/_private/optimizerTrace").isTextual());
        }
    }
    @Test void driverTimeoutAndFailedCleanupAreNotOptionalTraceFailures(){
        var query=new advisor.core.MysqlAdvisor().prepareAnalysis("SELECT id FROM t");
        for(boolean cleanup:new boolean[]{false,true}){
            var log=new java.util.ArrayList<String>();
            var st=WorkloadCompareTest.proxy(java.sql.Statement.class,(o,m,a)->{
                if(m.getName().equals("close") || m.getName().equals("setQueryTimeout"))return null;
                String sql=(String)a[0];log.add(sql);
                if(m.getName().equals("executeQuery")){
                    assertEquals(query.ordinaryExplainSql(),sql);
                    throw new java.sql.SQLException("private",cleanup?"42000":"HYT00");
                }
                if(cleanup && sql.contains("enabled=off"))throw new java.sql.SQLException("private cleanup");
                return false;
            });
            var c=WorkloadCompareTest.proxy(java.sql.Connection.class,(o,m,a)->{assertEquals("createStatement",m.getName());return st;});
            var row=json.createObjectNode();
            var failure=assertThrows(java.sql.SQLException.class,()->WorkloadTrace.capture(c,query,row,false));
            assertEquals(cleanup?"08006":"HYT00",failure.getSQLState());
            assertEquals("SET SESSION optimizer_trace='enabled=off'",log.getLast());
            assertFalse(row.toString().contains("private"));
        }
    }
    @Test void staleOrInsufficientTraceNeverBecomesEvidence(){
        for(var code:new String[]{"TRACE_QUERY_MISMATCH","TRACE_PRIVILEGES_MISSING"}){
            var row=json.createObjectNode();String expected="EXPLAIN SELECT 1";
            WorkloadTrace.record(row,expected,code.endsWith("MISMATCH")?"unrelated":expected,"SECRET_TRACE",0,code.endsWith("MISSING"),true);
            assertEquals(code,row.at("/optimizerTrace/reasonCode").asText());assertFalse(row.toString().contains("SECRET"));
        }
    }
    @Test void laterObservationCannotExposeAPreviousPrivateTrace(){
        var row=json.createObjectNode();
        row.putObject("_private").put("other","preserved");
        WorkloadTrace.record(row,"Q","Q","previous",0,false,true);
        WorkloadTrace.record(row,"Q","wrong","next",0,false,true);
        assertEquals("TRACE_QUERY_MISMATCH",row.at("/optimizerTrace/reasonCode").asText());
        assertFalse(row.path("_private").has("optimizerTrace"));
        assertEquals("preserved",row.at("/_private/other").asText());
        WorkloadTrace.record(row,"Q","Q","privateAgain",0,false,true);
        WorkloadTrace.record(row,"Q","Q","masked",0,false,false);
        assertFalse(row.path("_private").has("optimizerTrace"));
    }
    @Test void truncatedTraceIsNotCompleteAndTextIsPrivate(){
        var row=json.createObjectNode();
        WorkloadTrace.record(row,"Q","Q","SECRET",19,false,true);
        assertEquals("TRACE_TRUNCATED",row.at("/optimizerTrace/reasonCode").asText());
        assertEquals(19,row.at("/optimizerTrace/missingBytes").asLong());assertFalse(row.path("optimizerTrace").toString().contains("SECRET"));
        assertEquals("SECRET",row.at("/_private/optimizerTrace").textValue());
    }
}
