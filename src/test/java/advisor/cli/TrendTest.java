package advisor.cli;

import advisor.workload.*;
import java.nio.file.*;
import java.time.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TrendTest {
    @TempDir Path dir;
    SlowLog window(int day,String time,int n)throws Exception{
        Instant start=Instant.parse("2026-12-0"+day+"T00:00:00Z");
        var log=new SlowLog(new SlowLog.Filter(null,null,start,start.plusSeconds(3600)));
        log.read(Files.writeString(dir.resolve("input"),SlowLogTest.event(1,time,"select id from t where id=7;")
                .replace("12-01","12-0"+day).repeat(n)));
        return log;
    }
    @Test void separateVolumeAndLatencyWithReversibleSnapshots()throws Exception{
        var a=window(1,"1",10).report(false);var b=window(2,"2",20).report(false);
        var old=a.deepCopy();
        var diff=WorkloadTrend.compare(a,b,10,20);
        assertEquals("REGRESSION",diff.at("/0/status").asText());
        assertEquals(10,diff.at("/0/volumeSeconds").asDouble());
        assertEquals(20,diff.at("/0/latencySeconds").asDouble());
        assertEquals(30,diff.at("/0/changeSeconds").asDouble());assertEquals(old,a);
        assertEquals("LOW_SAMPLE",WorkloadTrend.compare(a,b,11,20).at("/0/status").asText());
        var c=window(3,"0.4",10).report(false);
        assertEquals("IMPROVEMENT",WorkloadTrend.compare(a,c,5,20).at("/0/status").asText());
        assertEquals("IMPROVEMENT",WorkloadTrend.compare(b,c,5,20).at("/0/status").asText());
    }
    @Test void rejectIncompatibleOrIncompleteReports()throws Exception{
        var a=window(1,"1",10).report(false);var b=window(2,"2",20).report(false);
        for(var wrong:java.util.List.of(a,a.deepCopy().put("scope","other"),a.deepCopy().put("version","other"),
                a.deepCopy().put("until","2026-12-01T03:00:00Z"),a.deepCopy().put("complete",false),
                a.deepCopy().put("accepted",11)))
            assertThrows(IllegalArgumentException.class,()->WorkloadTrend.compare(wrong,wrong==a?a:b,10,20));
    }
}
