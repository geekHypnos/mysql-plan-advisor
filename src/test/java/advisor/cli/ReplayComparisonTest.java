package advisor.cli;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.cli.WorkloadCompareTest.*;
import static advisor.cli.ReplayInputTest.*;

class ReplayComparisonTest {
    @TempDir Path dir;
    List<String> requests=new ArrayList<>(),executions=new ArrayList<>();
    String previous, fault="";
    int opens;
    Connection open(){
        opens++;
        return proxy(Connection.class,(o,m,a)->switch(m.getName()){
            case "createStatement","prepareStatement"->statement(a==null?null:(String)a[0]);
            case "close","abort"->null;
            default->throw new AssertionError(m);
        });
    }
    Statement statement(String prepared){
        return proxy(PreparedStatement.class,(o,m,a)->switch(m.getName()){
            case "close","setQueryTimeout","setString","getWarnings"->null;
            case "execute"->{requests.add((String)a[0]);yield false;}
            case "executeQuery"->query(prepared==null?(String)a[0]:prepared);
            default->throw new AssertionError(m);
        });
    }
    ResultSet query(String sql)throws SQLException{
        requests.add(sql);
        if(sql.startsWith("SELECT DATABASE"))return row("clone","reader@%");
        if(sql.startsWith("SHOW GRANTS"))return row("GRANT SELECT ON fixture.* TO reader@%");
        if(sql.startsWith("SHOW CREATE TABLE")){
            String table=sql.split("`")[1];
            return row(table,"CREATE TABLE "+table+"(id INT,k INT,region_id INT,state INT,created_at DATETIME) ENGINE=InnoDB");
        }
        if(sql.startsWith("EXPLAIN"))return row("{\"query_block\":{\"table\":{\"table_name\":\"a\",\"access_type\":\"ALL\"}}}");
        if(sql.contains("information_schema.columns"))return row("created_at","datetime","NO",null,null,null,null,null,null,null,null,null,null,null);
        if(sql.startsWith("SELECT COALESCE"))return row(10L);
        if(sql.startsWith("SELECT SQL_TEXT"))return row(previous,1L,fault.equals("missing") && executions.size()>18?null:previous.contains("DATE(")?5000000000L:1000000000L,11L);
        boolean business=sql.startsWith("SELECT a.id");
        if(business){
            executions.add(sql);previous=sql;
            if(fault.equals("exception") || fault.equals("reverse") && executions.size()==6)throw new SQLException("private_sentinel");
        }
        var md=proxy(ResultSetMetaData.class,(o,m,a)->switch(m.getName()){
            case "getColumnCount"->1;
            case "getColumnLabel","getColumnTypeName"->"id";
            case "getColumnType","getPrecision","getScale"->1;
            case "isSigned"->true;
            default->throw new AssertionError(m);
        });
        int[] i={0};
        return proxy(ResultSet.class,(o,m,a)->switch(m.getName()){
            case "next"->business && ++i[0]==1;
            case "getWarnings"->business && fault.equals("warning")?new SQLWarning("private_sentinel"):null;
            case "close"->null;
            case "getMetaData"->md;
            case "getBytes"->fault.equals("overflow")?new byte[257]:new byte[]{(byte)((fault.equals("mismatch") || fault.equals("reverse") && executions.size()==5)?executions.size():1)};
            default->throw new AssertionError(m+" "+sql);
        });
    }
    ReplayInputTest cli(){
        var cli=new ReplayInputTest();cli.dir=dir;cli.connector=(u,n,p)->open();return cli;
    }
    @Test void hardLimitsIncludeExactFiveSecondBoundary()throws Exception{
        int available=180;
        for(int i=0;i<5;i++){
            var budget=new WorkloadDeadline.Budget(120_000_000_000L,0,available);
            assertEquals(24_000_000_000L,budget.deadline);
            assertNull(budget.blocked(19_000_000_000L));
            assertEquals("INSUFFICIENT_TIME",budget.blocked(19_000_000_001L));
            for(int slot=0;slot<2;slot++){
                budget.start(List.of("query"));
                for(int j=0;j<18;j++)budget.submit("query");
                assertThrows(SQLException.class,()->budget.submit("query"));
            }
            available-=budget.executions();
            assertEquals(0,budget.remaining());
        }
        assertEquals(0,available);
        assertEquals("EXECUTION_LIMIT",new WorkloadDeadline.Budget(10_000_000_000L,0,17).blocked(0));
    }
    @Test void serialPairsOneSnapshot()throws Exception{
        var report=cli().run(0,file(second));
        assertEquals(1,opens);
        assertEquals(1,requests.stream().filter(s->s.startsWith("START TRANSACTION")).count());
        assertEquals(1,Collections.frequency(requests,"ROLLBACK"));
        assertEquals(36,executions.size(),report.toString());
        assertEquals(4,new HashSet<>(executions).size());
        for(var sql:executions)assertEquals(9,Collections.frequency(executions,sql));
        assertTrue(executions.getFirst().contains("02-29") && executions.get(18).contains("02-28"));
        assertEquals(requests.size(),report.at("/replayBudget/jdbcRequests").asInt());
        assertEquals("ALL_SAMPLED_GAIN",report.at("/items/0/replay/status").asText(),report.toString());
        assertEquals(1,report.at("/optimizationCoverage/stages/allSampledGain/templates").asInt());
        assertEquals(0,report.at("/optimizationCoverage/stages/recommended/templates").asInt(-1));
        assertEquals("root/table",report.at("/items/0/replay/samples/0/optimization/baseline/accessPlan/0/path").asText());
        assertEquals(144,report.at("/replayBudget/remainingExecutions").asInt());
    }
    @Test void privateReportIsExclusiveAndPublicTextDoesNotExposeIt()throws Exception{
        var cli=cli();
        var path=dir.resolve("saved");
        String[] flags={"--auto-optimize","--auto-shape","join3","--include-sql","--private-report",path.toString()};
        cli.run(0,file(second),flags);
        assertTrue(cli.output.contains("ALL_SAMPLED_GAIN"));
        assertFalse(cli.output.contains("_private"));
        var samples=WorkloadOnline.JSON.readTree(path.toFile()).at("/items/0/replay/samples");
        assertEquals(first,samples.at("/0/_private/sourceSql").asText());
        assertEquals(second,samples.at("/1/_private/sourceSql").asText());
        assertNotEquals(samples.at("/0/_private/candidateSql/0"),samples.at("/1/_private/candidateSql/0"));
        assertEquals("rw-------",java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(path)));
        cli.run(2,file(second),flags);
        assertEquals(1,opens);
    }
    @Test void reversedRoundStopsImmediatelyOnMismatch()throws Exception{
        fault="reverse";
        var report=cli().run(1,file(second));
        assertEquals(5,executions.size());
        assertEquals("RESULT_MISMATCH",report.at("/items/0/replay/status").asText());
        assertEquals(5,report.at("/replayBudget/businessExecutions").asInt());
    }
    @Test void failuresDebitAndStopWithoutRetry()throws Exception{
        for(var reason:List.of("exception","warning","overflow","mismatch","missing")){
            fault=reason;executions.clear();
            var report=cli().run(reason.equals("missing")?0:1,file(second));
            assertEquals(reason.equals("missing")?36:reason.equals("mismatch")?2:1,executions.size(),reason);
            assertEquals(executions.size(),report.at("/replayBudget/businessExecutions").asInt());
        }
    }
}
