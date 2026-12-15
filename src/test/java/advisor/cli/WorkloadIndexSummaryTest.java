package advisor.cli;

import advisor.core.IndexCandidate;
import advisor.internal.IndexEvidence;
import advisor.workload.PtDigestReader.*;
import advisor.workload.WorkloadRanking;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadIndexSummaryTest {
    private Template template(String id,String seconds){
        return new Template(id,"private_sentinel",1,new BigDecimal(seconds),null,null,null);
    }
    private final Digest digest=new Digest(List.of(template("A","70"),template("B","20"),template("C","10")),new BigDecimal("999"));
    private IndexEvidence key(String table,String alias,String status,String ddl,String... cols){
        return new IndexEvidence(table,List.of(cols),Map.of(),new IndexCandidate.Source(0,alias),Set.of("JOIN"),status,ddl);
    }
    private IndexEvidence need(String alias,String... cols){return key("t",alias,"NEEDS_TEST","v1",cols);}
    @Test void unionNotSumAndNoDisclosure(){
        var batch=new WorkloadIndexSummary("db");
        batch.accept("A",List.of(need("private_sentinel","a","b"),need("y","a","b"),need("y","c")));
        batch.accept("B",List.of(key("db.t","z","NEEDS_TEST","v1","a","b")));
        var doc=batch.report(digest,WorkloadRanking.top(digest,2));
        assertEquals(2,doc.path("groups").size());
        assertEquals(3,doc.at("/groups/0/sources").size());
        assertNotEquals(doc.at("/groups/0/sources/0/roleId").asText(),doc.at("/groups/0/sources/1/roleId").asText());
        assertEquals(90,doc.at("/groups/0/totalSeconds").asInt());
        assertEquals(2,doc.at("/groups/0/calls").asInt());
        assertEquals(70,doc.at("/groups/1/totalSeconds").asInt());
        assertEquals(2,doc.at("/needsTestCoverage/templates").asInt());
        assertEquals(90,doc.at("/needsTestCoverage/secondsPct").asInt());
        assertEquals(100,doc.path("importedSeconds").asInt());
        assertEquals("NOT_SELECTED",doc.at("/gaps/0/reasonCode").asText());
        assertFalse(doc.toString().contains("private_sentinel"));
    }
    @Test void statusPerSourceAndPrefixesDoNotMerge(){
        var batch=new WorkloadIndexSummary("db");
        batch.accept("A",List.of(need("x","a"),need("x","a","b"),need("x","b","a"),
                key("T","x","NEEDS_TEST","v1","a"),key("other.t","x","NEEDS_TEST","v1","a")));
        batch.accept("B",List.of(key("t","x","EXISTING_PREFIX_COVERS","v1","a")));
        var doc=batch.report(digest,WorkloadRanking.top(digest,2));
        assertEquals(5,doc.path("groups").size());
        assertEquals(70,doc.at("/needsTestCoverage/seconds").asInt());
        assertTrue(doc.toString().contains("POSSIBLE_PREFIX_OVERLAP"));
        assertTrue(doc.toString().contains("EXISTING_PREFIX_COVERS"));
        assertEquals(doc,batch.report(digest,WorkloadRanking.top(digest,2)));
    }
    @Test void driftRevokesOnlyOneTable(){
        var batch=new WorkloadIndexSummary("db");
        batch.accept("A",List.of(need("x","a")));
        batch.accept("B",List.of(key("t","x","NEEDS_TEST","v2","b"),key("u","z","NEEDS_TEST","v1","c")));
        var doc=batch.report(digest,WorkloadRanking.top(digest,2));
        assertEquals(20,doc.at("/needsTestCoverage/seconds").asInt());
        assertTrue(doc.toString().contains("DEFINITION_CHANGED"));
    }
    @Test void sameSourceDifferentUsageAndStatuses(){
        var batch=new WorkloadIndexSummary("db");
        var filter=key("t","x","EXISTING_PREFIX_COVERS","v1","a");
        var sort=new IndexEvidence("t",List.of("a"),Map.of(),filter.source(),Set.of("ORDER"),"NEEDS_TEST","v1");
        batch.accept("A",List.of(filter,sort,sort));
        batch.accept("B",List.of(filter));
        var doc=batch.report(digest,WorkloadRanking.top(digest,2));
        assertEquals("MIXED",doc.at("/groups/0/status").asText());
        assertEquals(3,doc.at("/groups/0/sources").size());
        assertEquals(70,doc.at("/groups/0/totalSeconds").asInt());
        assertEquals(2,doc.at("/groups/0/sourceTotals/templates").asInt());
        assertEquals(90,doc.at("/groups/0/sourceTotals/seconds").asInt());
    }
    @Test void nullPercentAndExactTotals(){
        var batch=new WorkloadIndexSummary("db");
        batch.accept("A",List.of(need("x","a")));
        var zero=new Digest(List.of(template("A","0")),null);
        assertTrue(batch.report(zero,WorkloadRanking.top(zero,1)).at("/groups/0/sharePct").isNull());
        var small=new Digest(List.of(template("A","0.100000001"),template("B","0.2")),null);
        batch.accept("B",List.of(need("x","a")));
        assertEquals(new BigDecimal("0.300000001"),batch.report(small,WorkloadRanking.top(small,2)).at("/groups/0/totalSeconds").decimalValue());
    }
    @Test void laterReadWithoutAKeyInvalidatesStaleHeat()throws Exception{
        var batch=new WorkloadIndexSummary("db");
        batch.accept("A",List.of(need("x","id")));
        var second=new WorkloadIndexSummary.Capture();
        var f=new advisor.mysql.BorrowedConnectionTest.Fake();
        f.expectedSql="SELECT id FROM t";
        f.tableDefinition="CREATE TABLE t (id INT) ENGINE=InnoDB";
        new advisor.core.MysqlAdvisor().prepareAnalysis(f.expectedSql,advisor.core.AnalyzeOptions.DEFAULT)
            .inspect(f.connection(),second.facts);
        assertTrue(second.facts.isEmpty());
        batch.accept("B",second.facts,second);
        var doc=batch.report(digest,WorkloadRanking.top(digest,2));
        assertTrue(doc.toString().contains("DEFINITION_CHANGED"));
        assertEquals(0,doc.at("/needsTestCoverage/seconds").asInt());
    }
}
