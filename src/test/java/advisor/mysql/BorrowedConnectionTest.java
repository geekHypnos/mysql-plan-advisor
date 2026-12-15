package advisor.mysql;

import advisor.core.*;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class BorrowedConnectionTest {
    public static final String SQL="select id from t";
    public static final String PLAN="{\"query_block\":{\"table\":{\"table_name\":\"t\",\"access_type\":\"ALL\",\"rows_examined_per_scan\":2000}}}";
    public static class Fake {
        public List<String[]> columnRows, indexRows=List.of();
        public Map<String,List<String[]>> columnsByTable=Map.of();
        public int[] sampleCounts;
        public boolean overGuardLimit;
        public SQLException guardError;
        public SQLException sampleError, dictionaryError;
        public String failingDictionaryFragment;
        public String tableDefinition="CREATE TABLE `t` (id int)";
        public String plan=PLAN, expectedSql=SQL, pinSql;
        public String rowFormat="Dynamic",pageBytes="16384";
        public String deniedIndexTable, columnNullability="NO";
        public boolean queryFails, metadataFails;
        public int calls, closed, stmts, results;
        public final List<String> queries=new ArrayList<>();
        static <T> T proxy(Class<T> type,InvocationHandler h) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},h));
        }
        // Older fixtures omit optional trailing information_schema.columns fields.
        String columnValue(String sql,String[] data,int position){
            if(sql.startsWith("SELECT column_name,data_type,is_nullable,character_set_name,collation_name") && position>=4)position+=7;
            if(position==13)return rowFormat;
            if(position==14)return pageBytes;
            if(position>=11 && position<=12 && position>data.length)return null;
            return data[position-1];
        }
        public Connection connection(){return proxy(Connection.class,(p,m,a)->{
            calls++;
            return switch(m.getName()){
                case "createStatement" -> stmt(null);
                case "prepareStatement" -> stmt((String)a[0]);
                case "close" -> {closed++;yield null;}
                default -> throw new AssertionError("Unexpected connection operation: "+m.getName());
            };
        });}
        private Statement stmt(String prepared){
            String[] table={null};
            return proxy(PreparedStatement.class,(p,m,a)->switch(m.getName()){
                case "close" -> {stmts++;yield null;}
                case "setQueryTimeout" -> {assertEquals(2,a[0]);yield null;}
                case "setString" -> {if((int)a[0]==2)table[0]=(String)a[1];yield null;}
                case "executeQuery" -> {
                    String sql=prepared==null?(String)a[0]:prepared; queries.add(sql);
                    boolean explain=sql.equals("EXPLAIN FORMAT=JSON "+expectedSql);
                    boolean identity=sql.startsWith("SHOW CREATE TABLE ");
                    boolean sample=sql.startsWith("SELECT /*+ MAX_EXECUTION_TIME(1000) */ COUNT(*)");
                    boolean guard=sql.startsWith("SELECT /*+ MAX_EXECUTION_TIME(1000) */ 1 FROM ");
                    if(guard && guardError!=null)throw guardError;
                    if(sample && sampleError!=null)throw sampleError;
                    boolean pin=sql.equals(pinSql);
                    assertTrue(pin || explain || sample || guard || identity || sql.contains("information_schema."),sql);
                    if(explain?queryFails:metadataFails) throw new SQLException("fixture");
                    if(failingDictionaryFragment!=null && sql.contains(failingDictionaryFragment))throw dictionaryError;
                    boolean keys=sql.contains("information_schema.statistics");
                    if(keys && table[0]!=null && table[0].equals(deniedIndexTable))throw new SQLException("denied");
                    var cols=table[0]==null?columnRows:columnsByTable.getOrDefault(table[0],columnRows);
                    int[] i={0};
                    yield proxy(ResultSet.class,(r,rm,args)->switch(rm.getName()){
                        case "next" -> ++i[0]<=(pin?0:guard?(overGuardLimit?1:0):sample?1:keys?indexRows.size():!explain && !identity && cols!=null?cols.size():1);
                        case "getString" -> sample?Integer.toString(sampleCounts[(int)args[0]-1]):explain?plan:identity?tableDefinition:keys?indexRows.get(i[0]-1)[(int)args[0]-1]:cols!=null?columnValue(sql,cols.get(i[0]-1),(int)args[0]):switch((int)args[0]){case 1->"id";case 2->"int";case 3->columnNullability;case 4,5,6,7,8,9,11,12->null;case 13->rowFormat;case 14->pageBytes;default->throw new AssertionError(args[0]);};
                        case "close" -> {results++;yield null;}
                        default -> throw new AssertionError(rm);
                    });
                }
                default -> throw new AssertionError(m);
            });
        }
    }
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void invalidInputNeverTouchesJdbc() {
        var f=new Fake();var c=f.connection();
        assertThrows(IllegalArgumentException.class,()->sdk.analyze(c,"delete from t",AnalyzeOptions.DEFAULT));
        assertThrows(IllegalArgumentException.class,()->sdk.explain(c,"select 1; select 2"));
        assertEquals(0,f.calls);
    }
    @Test void explainOnlyClosesOwnedResources() throws Exception {
        var f=new Fake();assertEquals(FakePlan(),sdk.explain(f.connection(),SQL));
        assertEquals(List.of("EXPLAIN FORMAT=JSON "+SQL),f.queries);
        assertEquals(1,f.results);assertEquals(1,f.stmts);assertEquals(0,f.closed);
    }
    private String FakePlan(){return PLAN;}
    @Test void analyzeReadsMetadataAndNeverExecutesTheSelect() throws Exception {
        var f=new Fake();var r=sdk.analyze(f.connection(),SQL,AnalyzeOptions.DEFAULT);
        assertEquals("FULL_TABLE_SCAN",r.findings().getFirst().code());assertTrue(r.warnings().isEmpty());
        assertEquals(4,f.queries.size());assertEquals(4,f.results);assertEquals(4,f.stmts);assertEquals(0,f.closed);
    }
    @Test void nullabilityIsReadWithTheExistingColumnQuery() throws Exception {
        for(String flag:Arrays.asList("YES","NO",null)){
            var f=new Fake(); f.columnNullability=flag; f.expectedSql="SELECT id FROM t WHERE id IS NULL";
            var report=sdk.analyze(f.connection(),f.expectedSql,AnalyzeOptions.DEFAULT);
            assertEquals("YES".equals(flag),!report.indexCandidates().isEmpty());
            assertEquals(4,f.queries.size());
            assertTrue(f.queries.stream().anyMatch(q->q.startsWith("SELECT column_name,data_type,is_nullable")));
        }
    }
    @Test void onlineAndOfflineShareSqlAndPlanRules() throws Exception {
        var f=new Fake();f.expectedSql="select id from t where YEAR(id)=2025 limit 10000,1";
        var online=sdk.analyze(f.connection(),f.expectedSql,AnalyzeOptions.DEFAULT);
        assertEquals(online.findings(),sdk.analyzeExplain(f.expectedSql,f.plan).findings());
        assertEquals(3,online.findings().size());
    }
    @Test void metadataFailurePreservesFindings() throws Exception {
        var f=new Fake();f.metadataFails=true;
        var r=sdk.analyze(f.connection(),SQL,AnalyzeOptions.DEFAULT);
        assertFalse(r.warnings().isEmpty());assertFalse(r.findings().isEmpty());assertEquals(0,f.closed);
    }
    @Test void failuresDoNotTakeOwnership(){
        var f=new Fake();f.queryFails=true;
        assertThrows(SQLException.class,()->sdk.explain(f.connection(),SQL));
        assertEquals(1,f.stmts);assertEquals(0,f.results);assertEquals(0,f.closed);
        f.queryFails=false;f.plan="broken";
        assertThrows(IllegalArgumentException.class,()->sdk.analyze(f.connection(),SQL,AnalyzeOptions.DEFAULT));
        assertEquals(0,f.closed);
    }
}
