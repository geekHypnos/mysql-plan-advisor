package advisor.workload;
import org.junit.jupiter.api.Test;
import static advisor.workload.PtDigestReaderTest.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadRankingTest {
    @Test void totalSecondsNotMaxSingleCallAndNotTopSum() throws Exception {
        var r=WorkloadRanking.top(fixture("json"),1);
        assertEquals(2,r.importedCount()); var a=r.rows().getFirst();assertEquals(1,a.rank());
        assertTrue(a.template().fingerprint().startsWith("update"));assertEquals("REPORT",r.denominatorScope());
        assertEquals(55.56,a.sharePct().doubleValue(),0.001);assertEquals(5000.0015,a.meanMs().doubleValue(),1e-7);
    }
    @Test void manualRankingByTotalNotCallCountOrLatency() throws Exception {
        String a=row("A","100").replace("query_count\":2","query_count\":1000");
        String b=row("B","20");
        String c=row("C","1").replace("query_count\":2","query_count\":1");
        var r=WorkloadRanking.top(read(report(c,b,a)),2);
        assertEquals(java.util.List.of("A","B"),r.rows().stream().map(x->x.template().checksum()).toList());
        assertEquals(100,r.rows().get(0).meanMs().intValueExact());assertEquals(10000,r.rows().get(1).meanMs().intValueExact());
        assertEquals(121,r.denominatorSeconds().intValueExact());
    }
    @Test void exactOrderThenChecksumAndExplicitFallback() throws Exception {
        var d=read(report(row("AB","0.10000001"),row("CD","0.10000002"),row("EF","0.10000002")));
        var r=WorkloadRanking.top(d,100);assertEquals("IMPORTED",r.denominatorScope());
        assertEquals(java.util.List.of("CD","EF","AB"),r.rows().stream().map(x->x.template().checksum()).toList());
        assertThrows(IllegalArgumentException.class,()->WorkloadRanking.top(d,0));
        assertThrows(IllegalArgumentException.class,()->WorkloadRanking.top(d,101));
    }
    @Test void topOneDoesNotRedefineEitherDenominator() throws Exception {
        String subset=report(row("AB","100"),row("CD","20"));
        var imported=WorkloadRanking.top(read(subset),1);
        var global=WorkloadRanking.top(read(subset.replace("{\"classes","{\"global\":{\"metrics\":{\"Query_time\":{\"sum\":200}}},\"classes")),1);
        assertEquals(83.33,imported.rows().getFirst().sharePct().doubleValue(),0.0001);
        assertEquals(50.0,global.rows().getFirst().sharePct().doubleValue(),0.0001);
        assertEquals(2,global.importedCount());
    }
    @Test void inconsistentGlobalAndZeroDenominators() throws Exception {
        var d=read(report(row("AB","1")).replace("{\"classes","{\"global\":{\"metrics\":{\"Query_time\":{\"sum\":0}}},\"classes"));
        assertEquals("IMPORTED",WorkloadRanking.top(d,1).denominatorScope());
        var z=read(report(row("AB","0").replace("query_count\":2","query_count\":0")));
        var item=WorkloadRanking.top(z,1).rows().getFirst();assertNull(item.meanMs());assertNull(item.sharePct());
    }
}
