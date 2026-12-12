package advisor.mysql;

import advisor.core.*;
import java.util.*;
import java.sql.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IndexSamplingTest {
    final BorrowedConnectionTest.Fake f=new BorrowedConnectionTest.Fake();
    final MysqlAdvisor sdk=new MysqlAdvisor();
    static final String SQL="SELECT spare FROM fixture.t WHERE low_key=1 AND high_key=99 AND r>2 AND s>3 ORDER BY spare";
    IndexSamplingTest(){
        f.tableDefinition="CREATE TABLE t (low_key int, high_key int, r int, s int, spare int) ENGINE=InnoDB";
        f.columnRows=new ArrayList<>();
        for(String name:List.of("low_key","high_key","r","s","spare"))
            f.columnRows.add(new String[]{name,"int","YES",null,null,null,null,null,null});
    }
    SampledIndexes sample(String sql,int limit,double threshold)throws Exception{
        return sdk.sampleIndexCandidates(f::connection,sql,AnalyzeOptions.DEFAULT,limit,threshold);
    }
    List<String> probes(){return f.queries.stream().filter(s->s.startsWith("SELECT /*+ MAX_EXECUTION_TIME")).toList();}
    @Test void zeroColumnPolicySkipsMetadataAndSamplingButNotInputValidation()throws Exception{
        var disabled=new AnalyzeOptions(1000,10,10000,767,3072,0);
        var report=sdk.sampleIndexCandidates(()->{throw new AssertionError("unexpected connection");},SQL,disabled,10,0);
        assertEquals(0,report.aggregateRequests());assertTrue(report.samples().isEmpty());assertTrue(report.indexCandidates().isEmpty());
        assertFalse(report.warnings().isEmpty());
        assertTrue(sdk.reviewQueryIndexes(f.connection(),SQL,disabled).indexCandidates().isEmpty());
        assertThrows(UnboundParameterException.class,()->sdk.reviewQueryIndexes(f.connection(),SQL.replace("=99","=?"),disabled));
        assertTrue(f.queries.isEmpty());
    }
    @Test void oneBoundedAggregateRanksBeforeThreeColumnCapAndRangeChoice()throws Exception{
        f.sampleCounts=new int[]{10,9,2,3,8}; // columns in alphabetical order: high_key, low_key, r, s
        var report=sample(SQL,10,20);
        assertEquals(List.of("high_key","low_key","s"),report.indexCandidates().getFirst().columns());
        assertEquals(1,report.aggregateRequests());assertEquals(4,report.samples().size());
        assertTrue(report.samples().stream().anyMatch(s->s.table().equals("fixture.t") && s.column().equals("high_key") && s.distinctNonNull()==9 && s.rows()==10));
        assertEquals(List.of("SELECT /*+ MAX_EXECUTION_TIME(1000) */ COUNT(*), COUNT(DISTINCT `high_key`), COUNT(DISTINCT `low_key`), COUNT(DISTINCT `r`), COUNT(DISTINCT `s`) FROM (SELECT `high_key`, `low_key`, `r`, `s` FROM `fixture`.`t` LIMIT 11) AS sample_rows"),probes());
        assertEquals(1,f.closed);assertFalse(f.queries.contains(SQL));
        assertTrue(f.queries.stream().noneMatch(s->s.startsWith("EXPLAIN")));
    }
    @Test void excludesOnlyStrictlyBelowExplicitThresholdAndDoesNotReinsertViaOrderBy()throws Exception{
        f.sampleCounts=new int[]{10,9,2,3,8};
        var report=sample(SQL.replace("ORDER BY spare","ORDER BY low_key"),10,30);
        assertEquals(List.of("high_key","s"),report.indexCandidates().getFirst().columns());
        assertTrue(report.warnings().stream().anyMatch(w->w.contains("low_key") && w.contains("20")));
    }
    @Test void emptyTruncatedOrInvalidCountsAreNotUsedAsZeroOrAsAnEstimate()throws Exception{
        for(int[] counts:List.of(new int[]{0,0,0,0,0},new int[]{11,9,2,3,8},new int[]{10,11,2,3,8})){
            f.sampleCounts=counts;var r=sample(SQL,10,100);
            assertEquals(1,r.aggregateRequests());assertTrue(r.samples().isEmpty());assertFalse(r.warnings().isEmpty());
            assertEquals(List.of("low_key","high_key","r"),r.indexCandidates().getFirst().columns());
        }
    }
    @Test void selfJoinSharesCountsButNeverSharesPredicateBuckets()throws Exception{
        f.sampleCounts=new int[]{10,6,6};
        var r=sample("SELECT * FROM t a JOIN t b ON a.low_key=b.high_key WHERE a.high_key=1",10,0);
        assertEquals(1,probes().size());
        assertEquals(Set.of(List.of("low_key","high_key"),List.of("high_key")),
            new HashSet<>(r.indexCandidates().stream().map(IndexCandidate::columns).toList()));
    }
    @Test void notNullSingleKeyIsStructuralEvidenceNotInventedSampleRows()throws Exception{
        f.tableDefinition="CREATE TABLE t (low_key int NOT NULL, high_key int NOT NULL, UNIQUE KEY uk (high_key)) ENGINE=InnoDB";
        f.columnRows.get(1)[2]="NO";
        f.sampleCounts=new int[]{10,3};
        var r=sample("SELECT low_key FROM t WHERE low_key=1 AND high_key=2",10,0);
        assertEquals(List.of("high_key","low_key"),r.indexCandidates().getFirst().columns());
        assertEquals(List.of(new SampledIndexes.UniqueColumn("t","high_key")),r.uniqueColumns());
        assertEquals(1,r.samples().size());assertFalse(probes().getFirst().contains("high_key"));
        assertEquals(1,f.queries.stream().filter(q->q.startsWith("SHOW CREATE TABLE")).count());
    }
    @Test void nullableAndCompositeUniqueKeysCannotBypassMeasurement()throws Exception{
        for(var ddl:List.of("UNIQUE KEY uk (high_key)) ENGINE=InnoDB","UNIQUE KEY uk (high_key,low_key)) ENGINE=InnoDB")){
            f.tableDefinition="CREATE TABLE t (low_key int, high_key int, "+ddl;
            f.sampleCounts=new int[]{10,3,3};
            var r=sample("SELECT low_key FROM t WHERE low_key=1 AND high_key=2",10,0);
            assertTrue(r.uniqueColumns().isEmpty());assertEquals(2,r.samples().size());
            assertEquals(List.of("low_key","high_key"),r.indexCandidates().getFirst().columns());
        }
    }
    @Test void fixedNullableShortcutIsExplicitAndIsNeverReportedAsMeasured()throws Exception{
        f.tableDefinition="CREATE TABLE t (high_key int, low_key int, UNIQUE KEY uk (high_key)) ENGINE=InnoDB";
        f.sampleCounts=new int[]{4,2};
        var r=sdk.sampleOnIsolatedSnapshot(f.connection(),"SELECT low_key FROM t WHERE high_key=2 AND low_key=3",false,AnalyzeOptions.DEFAULT,8,0,true);
        assertEquals(List.of(new SampledIndexes.UniqueColumn("t","high_key")),r.fixedNullableAssumptions());
        assertTrue(r.uniqueColumns().isEmpty());assertEquals(1,r.samples().size());assertEquals("low_key",r.samples().getFirst().column());
        assertEquals(1,r.aggregateRequests());assertFalse(probes().getFirst().contains("high_key"));
        assertEquals(List.of("high_key","low_key"),r.indexCandidates().getFirst().columns());
    }
    @Test void declaredWideColumnNoMaterializationAndUnknownSlotDoesNotJump()throws Exception{
        f.columnRows.get(0)[1]="varchar";f.columnRows.get(0)[3]="3000";f.columnRows.get(0)[4]="12000";
        f.sampleCounts=new int[]{100,95,3};
        var r=sample("SELECT * FROM t WHERE r=2 AND low_key='x' AND high_key=3",4096,0);
        assertEquals(List.of("high_key","low_key","r"),r.indexCandidates().getFirst().columns());
        assertFalse(probes().getFirst().contains("low_key"));
        assertTrue(r.warnings().stream().anyMatch(w->w.contains("low_key")));
    }
    @Test void permissionDegradesButTimeoutIsTerminalAndClosesOwnedConnection()throws Exception{
        f.sampleError=new SQLException("private", "42000",1143);
        var r=sample(SQL,10,99);assertTrue(r.samples().isEmpty());assertFalse(r.indexCandidates().isEmpty());
        assertFalse(r.warnings().toString().contains("private"));
        f.sampleError=new SQLTimeoutException("timeout");
        assertThrows(SQLTimeoutException.class,()->sample(SQL,10,0));
        assertEquals(2,probes().size());assertEquals(2,f.closed);
    }
    @Test void metadataTimeoutStopsAtFailingReadEvenBeforeTheFirstAggregate(){
        for(var stage:List.of("SHOW CREATE TABLE","information_schema.columns","information_schema.statistics")){
            f.queries.clear();f.failingDictionaryFragment=stage;f.dictionaryError=new SQLTimeoutException("private");
            assertThrows(SQLTimeoutException.class,()->sample(SQL,10,0),stage);
            assertTrue(f.queries.getLast().contains(stage));assertTrue(probes().isEmpty());
        }
        assertEquals(3,f.closed);
    }
    @Test void permissionErrorWithChainedDisconnectDoesNotMasqueradeAsPartialSample(){
        f.sampleError=new SQLException("private","42000",1142);
        f.sampleError.setNextException(new SQLRecoverableException("lost","08006"));
        assertThrows(SQLException.class,()->sample(SQL,10,0));
        assertEquals(1,f.closed);
    }
    @Test void lobIsNotMaterializedEvenWhenItsDeclaredWidthFits()throws Exception{
        var t=f.columnRows.getFirst();t[1]="tinytext";t[3]="255";t[4]="255";t[8]="1";
        var r=sample("SELECT * FROM t WHERE low_key='a'",10,100);
        assertTrue(probes().isEmpty());assertEquals(0,r.aggregateRequests());assertTrue(r.samples().isEmpty());assertFalse(r.warnings().isEmpty());
        assertFalse(r.indexCandidates().isEmpty(),"bounded prefix index suggestion remains available");
    }
    @Test void rankingPrecedesColumnCapAndSortOnlyDoesNotReadRows()throws Exception{
        f.sampleCounts=new int[]{10,1,2,3,9};
        var r=sample("SELECT * FROM t WHERE high_key=1 AND low_key=2 AND r=3 AND s=4",10,0);
        assertEquals(List.of("s","r","low_key"),r.indexCandidates().getFirst().columns());
        r=sample("SELECT spare FROM t ORDER BY spare,low_key",10,90);
        assertEquals(1,probes().size());assertTrue(r.samples().isEmpty());
        assertEquals(List.of("spare","low_key"),r.indexCandidates().getFirst().columns());
    }
    @Test void nonLocalOrUnconfirmedEngineNeverReadsData(){
        for(String engine:List.of("FEDERATED","MRG_MyISAM","UNKNOWN")){
            f.tableDefinition="CREATE TABLE t (low_key int PRIMARY KEY) ENGINE="+engine;
            var r=assertDoesNotThrow(()->sample("SELECT * FROM t WHERE low_key=1",10,100));
            assertTrue(probes().isEmpty());assertTrue(r.samples().isEmpty());assertTrue(r.uniqueColumns().isEmpty());
            assertFalse(r.warnings().isEmpty());assertFalse(r.indexCandidates().isEmpty());
        }
    }
    @Test void ordinaryAnalyzeAndShadowedObjectsNeverProbeRows()throws Exception{
        f.expectedSql=SQL;
        sdk.analyze(f.connection(),SQL,AnalyzeOptions.DEFAULT);
        assertTrue(probes().isEmpty());assertEquals(0,f.closed);
        f.tableDefinition="CREATE TEMPORARY TABLE t (low_key int)";
        var r=sample(SQL,10,0);assertTrue(probes().isEmpty());assertTrue(r.indexCandidates().isEmpty());assertFalse(r.warnings().isEmpty());
    }
    @Test void rejectInvalidRequestsBeforeOpeningConnection(){
        VerificationConnectionFactory no=()->{throw new AssertionError("opened connection");};
        for(String sql:List.of("DELETE FROM t","SELECT * FROM t WHERE id=?","SELECT * FROM t,u,v,w,x"))
            assertThrows(IllegalArgumentException.class,()->sdk.sampleIndexCandidates(no,sql,AnalyzeOptions.DEFAULT,10,0));
        for(double threshold:new double[]{-1,101,Double.NaN})
            assertThrows(IllegalArgumentException.class,()->sdk.sampleIndexCandidates(no,SQL,AnalyzeOptions.DEFAULT,10,threshold));
        for(int rows:new int[]{0,4097})
            assertThrows(IllegalArgumentException.class,()->sdk.sampleIndexCandidates(no,SQL,AnalyzeOptions.DEFAULT,rows,0));
    }
    @Test void packedLabelBudgetDoesNotUseTheEncodedIndexWidth()throws Exception{
        for(String octets:Arrays.asList("12000",null)){
            f.columnRows.set(0,new String[]{"low_key","enum","YES",null,octets,null,null,null,null,"enum('a','b')"});
            var r=sample("SELECT * FROM t WHERE low_key='a'",4096,50);
            assertEquals(List.of("low_key"),r.indexCandidates().getFirst().columns());
            assertTrue(probes().isEmpty());assertTrue(r.samples().isEmpty());
            assertTrue(r.warnings().stream().anyMatch(w->w.contains("low_key")));
        }
        f.columnRows.getFirst()[4]="8";f.sampleCounts=new int[]{10,2};
        assertEquals(1,sample("SELECT * FROM t WHERE low_key='a'",4096,0).samples().size());
    }
    @Test void optionalGuardSeparatesBoundChecksFromAggregatesAndFailsClosed()throws Exception{
        f.sampleCounts=new int[]{10,9,2,3,8};
        var c=f.connection();
        var sampled=sdk.sampleOnIsolatedSnapshot(c,SQL,false,AnalyzeOptions.DEFAULT,10,20,false,SampledIndexes.RowGuard.SOAR_HALF);
        assertEquals(1,sampled.rowGuardRequests());assertEquals(1,sampled.aggregateRequests());
        assertEquals("SELECT /*+ MAX_EXECUTION_TIME(1000) */ 1 FROM `fixture`.`t` LIMIT 10,1",probes().getFirst());
        for(boolean over:List.of(true,false)){
            f.queries.clear();f.overGuardLimit=over;
            if(!over)f.guardError=new SQLException("hidden","42000",1142);
            var skipped=sdk.sampleOnIsolatedSnapshot(c,SQL,false,AnalyzeOptions.DEFAULT,10,20,false,SampledIndexes.RowGuard.SOAR_HALF);
            assertEquals(over?4:0,skipped.fixedRowAssumptions().size());
            assertEquals(1,skipped.rowGuardRequests());assertEquals(0,skipped.aggregateRequests());
            assertEquals(1,probes().size());assertTrue(skipped.samples().isEmpty());
            assertFalse(skipped.warnings().isEmpty());assertFalse(skipped.warnings().toString().contains("hidden"));
        }
        f.queries.clear();f.guardError=new SQLTimeoutException();
        assertThrows(SQLTimeoutException.class,()->sdk.sampleOnIsolatedSnapshot(c,SQL,false,AnalyzeOptions.DEFAULT,10,20,false,SampledIndexes.RowGuard.SOAR_HALF));
        assertEquals(1,probes().size());assertEquals(0,f.closed);
    }
}
