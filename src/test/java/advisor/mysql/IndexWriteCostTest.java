package advisor.mysql;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.mysql.IndexWriteCost.*;

class IndexWriteCostTest {
    @Test void nearestRankUsesWholeWindow(){
        long[] ns=new long[1000];
        Arrays.setAll(ns,i->(1000L-i)*1000000);
        var sample=measure(ns,2_000_000_000L);
        assertEquals(500,sample.get("p50Ms").asDouble());
        assertEquals(950,sample.get("p95Ms").asDouble());
        assertEquals(990,sample.get("p99Ms").asDouble());
        assertEquals(500,sample.get("singleWriterTps").asDouble());
        assertEquals(1000,sample.get("latencyNs").size());
        assertThrows(IllegalArgumentException.class,()->measure(new long[999],1));
        assertThrows(IllegalArgumentException.class,()->measure(ns,0));
    }
    @Test void thresholdsAndConflictingSignals(){
        assertEquals(1,flags(100,90,1,1));
        assertEquals(0,flags(100,90.01,1,1.99));
        assertEquals(2,flags(100,101,5,6));
        assertEquals(0,flags(100,101,6,7));
        assertEquals(3,flags(100,90,5,6));
        assertEquals(-1,flags(0,90,5,6));
        assertEquals("MIXED",status(1,2));
        assertEquals("MIXED",status(0,2));
        assertEquals("UNKNOWN",status(-1,3));
        assertEquals("WRITE_REGRESSION",status(3,2));
        assertEquals("NO_CLEAR_REGRESSION",status(0,0));
        assertEquals("READ_GAIN_WITH_WRITE_COST",balance("INDEX_ONLY",List.of("UNKNOWN","WRITE_REGRESSION")));
        assertEquals("WRITE_COST_UNKNOWN",balance("COMBINED_GAIN",List.of()));
    }
    @Test void failedOrUncertainCommitStopsWithoutRetry()throws Exception{
        for(String failure:List.of("timeout","lost","count")){
            var calls=new java.util.concurrent.atomic.AtomicInteger();
            var ps=(java.sql.PreparedStatement)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{java.sql.PreparedStatement.class},(o,m,a)->{
                    if(!m.getName().equals("executeUpdate"))return null;
                    calls.incrementAndGet();
                    if(failure.equals("timeout"))throw new java.sql.SQLTimeoutException();
                    return failure.equals("count")?0:1;
                });
            var c=(java.sql.Connection)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{java.sql.Connection.class},(o,m,a)->switch(m.getName()){
                    case "prepareStatement"->ps;
                    case "commit"->throw new java.sql.SQLNonTransientConnectionException();
                    default->null;
                });
            assertThrows(java.sql.SQLException.class,()->execute(c,Track.DATE_INSERT));
            assertEquals(1,calls.get());
        }
    }
}
