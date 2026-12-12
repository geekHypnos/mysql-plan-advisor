package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.mysql.BorrowedConnectionTest.Fake.proxy;
import static org.junit.jupiter.api.Assertions.*;

class TraditionalCaptureTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final String sql="select id from t";
    final String plan="EXPLAIN FORMAT=TRADITIONAL "+sql, warnings="SHOW WARNINGS",
            cost="SHOW SESSION STATUS WHERE Variable_name = 'Last_query_cost'";
    final List<String> queries=new ArrayList<>();
    int statements,results;
    final Map<String,String[][]> data=new HashMap<>(Map.of(
        plan,new String[][]{{"SIMPLE","t","ALL","25000",null,"value|with\tseparators"}},
        warnings,new String[][]{{"Warning","1681","deprecated"},{"Note","1003","expanded SQL with private literal"}},
        cost,new String[][]{{"Last_query_cost","10000.50"}}));
    String fail;
    SQLException failure=new SQLException("private server error");
    private Connection connection(){
        return proxy(Connection.class,(c,m,a)->{
            assertEquals("createStatement",m.getName());
            return proxy(Statement.class,(s,op,argv)->{
                if(op.getName().equals("close")){statements++;return null;}
                assertEquals("executeQuery",op.getName());
                String query=(String)argv[0];queries.add(query);
                if(query.equals(fail))throw failure;
                var rows=Objects.requireNonNull(data.get(query),query);
                String[] labels=query.equals(plan)?new String[]{"select_type","table","type","rows","ref","Extra"}:
                    query.equals(warnings)?new String[]{"Level","Code","Message"}:new String[]{"Variable_name","Value"};
                int[] row={-1};
                return proxy(ResultSet.class,(rs,call,args)->switch(call.getName()){
                    case "close" -> {results++;yield null;}
                    case "next" -> ++row[0]<rows.length;
                    case "getString" -> rows[row[0]][(Integer)args[0]-1];
                    case "getMetaData" -> proxy(ResultSetMetaData.class,(md,method,ma)->switch(method.getName()){
                        case "getColumnCount" -> labels.length;
                        case "getColumnLabel" -> labels[(Integer)ma[0]-1];
                        default -> throw new AssertionError(method);
                    });
                    default -> throw new AssertionError(call);
                });
            });
        });
    }
    private TraditionalPlan run(boolean wantWarnings,boolean wantCost,double threshold)throws SQLException{
        return sdk.explainTraditional(connection(),sql,TraditionalPlan.Options.DEFAULT,new TraditionalPlan.Capture(wantWarnings,wantCost,threshold));
    }
    @Test void defaultOnlyCollectsPlanAndKeepsCellContents()throws Exception{
        var r=sdk.explainTraditional(connection(),sql);
        assertEquals(List.of(plan),queries);assertEquals(1,statements);assertEquals(1,results);
        assertNull(r.session());assertEquals("NULL",r.rows().getFirst().get("ref"));assertEquals("value|with\tseparators",r.rows().getFirst().get("extra"));
        assertEquals(List.of("ACCESS_TYPE","NO_REF","ESTIMATED_ROWS"),r.findings().stream().map(Finding::code).toList());
        assertFalse(r.toString().contains("private literal"));
    }
    @Test void collectsOnlyRequestedSessionEvidenceOnSameConnection()throws Exception{
        var r=run(true,true,9999);assertEquals(List.of(plan,warnings,cost),queries);
        assertEquals(3,statements);assertEquals(3,results);
        var d=r.session();assertEquals(1,d.warnings().size());var note=d.warnings().getFirst();
        assertEquals(1003,note.code());assertEquals("Note",note.level());assertTrue(note.message().contains("private literal"));
        assertEquals(10000.50,d.lastQueryCost());assertTrue(d.unavailable().isEmpty());
        var h=r.findings().getLast();assertEquals("HIGH_QUERY_COST",h.code());
        assertEquals("session.lastQueryCost",h.evidence().getFirst().path());assertEquals("cost units",h.evidence().getFirst().unit());
    }
    @Test void thresholdIsStrictAndZeroIsNotMissing()throws Exception{
        var r=run(false,true,10000.50);assertNull(r.session().warnings());assertEquals(List.of(plan,cost),queries);
        assertTrue(r.findings().stream().noneMatch(h->h.code().equals("HIGH_QUERY_COST")));
        data.put(cost,new String[][]{{"last_query_cost","0"}});assertEquals(0d,run(false,true,0).session().lastQueryCost());
    }
    @ParameterizedTest @ValueSource(strings={"timeout","08S01","HY008","70100","recoverable","wrapped","3024"})
    void failedSessionNeverProceedsFromWarningsToCost(String type){
        fail=warnings;
        failure=switch(type){
            case "timeout" -> new SQLTimeoutException();
            case "recoverable" -> new SQLRecoverableException();
            case "wrapped" -> new SQLException("driver wrapper",new SQLNonTransientConnectionException());
            case "3024" -> new SQLException("query timed out","HY000",3024);
            default -> new SQLException("session terminated",type);
        };
        assertThrows(SQLException.class,()->run(true,true,9999));
        assertEquals(List.of(plan,warnings),queries);assertEquals(2,statements);assertEquals(1,results);
    }
    @Test void optionalCostTimeoutCannotBecomeSuccessfulCapture(){
        fail=cost;failure=new SQLTimeoutException();
        assertThrows(SQLTimeoutException.class,()->run(false,true,9999));
        assertEquals(List.of(plan,cost),queries);
    }
    @Test void unavailableWarningsAreNotTheSameAsAnEmptyResult()throws Exception{
        fail=warnings;var d=run(true,true,9999).session();
        assertNull(d.warnings());assertEquals(List.of("warnings"),d.unavailable());assertEquals(10000.50,d.lastQueryCost());
        assertFalse(d.toString().contains("private server error"));
        assertEquals(3,statements);assertEquals(2,results);
        fail=null;queries.clear();data.put(warnings,new String[0][]);
        d=run(true,false,9999).session();assertEquals(List.of(),d.warnings());assertNull(d.lastQueryCost());assertTrue(d.unavailable().isEmpty());
        assertEquals(List.of(plan,warnings),queries);
    }
    @ParameterizedTest @ValueSource(strings={"-1","NaN","Infinity","not numeric","","wrong variable","missing","multiple"})
    void malformedCostDoesNotDiscardPlanOrInventCost(String v)throws Exception{
        data.put(cost,switch(v){
            case "missing" -> new String[0][];
            case "multiple" -> new String[][]{{"last_query_cost","20000"},{"last_query_cost","1"}};
            case "wrong variable" -> new String[][]{{"lastXqueryXcost","20000"}};
            default -> new String[][]{{"last_query_cost",v}};
        });
        var r=run(false,true,0);assertNull(r.session().lastQueryCost());assertEquals(List.of("lastQueryCost"),r.session().unavailable());
        assertFalse(r.rows().isEmpty());assertTrue(r.findings().stream().noneMatch(h->h.code().equals("HIGH_QUERY_COST")));
    }
    @Test void malformedWarningRowDropsPartialListOnly()throws Exception{
        data.put(warnings,new String[][]{{"Note","1003","partial sensitive text"},{"Warning",null,"bad row"}});
        var d=run(true,true,9999).session();
        assertNull(d.warnings());assertEquals(List.of("warnings"),d.unavailable());assertNotNull(d.lastQueryCost());
        assertFalse(d.toString().contains("partial sensitive text"));
        assertEquals(3,statements);assertEquals(3,results);
    }
    @Test void rawWarningsAreOptInEvenInJson()throws Exception{
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        assertFalse(json.valueToTree(sdk.explainTraditional(connection(),sql)).has("session"));
        var r=run(true,true,9999);
        assertEquals(1003,json.valueToTree(r).at("/session/warnings/0/code").intValue());
        assertEquals(10000.50,json.valueToTree(r).at("/session/lastQueryCost").doubleValue());
    }
    @Test void noRowsIsFailedExplainNotEmptySuccess(){
        data.put(plan,new String[0][]);assertThrows(SQLException.class,()->run(true,true,9999));
        assertEquals(List.of(plan),queries);assertEquals(1,statements);assertEquals(1,results);
    }
    @Test void missingPlanNeverReadsLeftoverSessionDiagnostics(){
        fail=plan;assertThrows(SQLException.class,()->run(true,true,9999));assertEquals(List.of(plan),queries);
        assertEquals(1,statements);assertEquals(0,results);
    }
    @ParameterizedTest @ValueSource(strings={"select id from t where id=?","delete from t","select id from t for update","select 1;select 2","EXPLAIN ANALYZE SELECT 1"})
    void validateBeforeJdbc(String input){
        assertThrows(IllegalArgumentException.class,()->sdk.explainTraditional(connection(),input));
        assertTrue(queries.isEmpty());assertEquals(0,statements);
    }
}
