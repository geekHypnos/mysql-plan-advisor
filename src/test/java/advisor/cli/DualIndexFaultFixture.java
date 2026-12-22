package advisor.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Only tests can inject a connection opener. The actual query, checks and result are never stubbed. */
public final class DualIndexFaultFixture {
    private DualIndexFaultFixture(){}
    private enum Fault { DRIFT, SHADOW, DISCONNECT }

    public static void check(String[] flags,Statement admin)throws Exception{
        var args=new ArrayList<>(List.of(flags));
        args.addAll(List.of("--auto-optimize","--format","json"));
        for(var fault:Fault.values()){
            var opened=new AtomicInteger();
            var out=new StringWriter();
            var err=new StringWriter();
            if(fault==Fault.SHADOW)admin.execute("GRANT CREATE TEMPORARY TABLES ON fixture.* TO 'reader'@'%'");
            int code=Main.run(args.toArray(String[]::new),new StringReader("fixture-pass\n"),
                new PrintWriter(out,true),new PrintWriter(err,true),(url,user,password)->{
                    int n=opened.incrementAndGet();
                    if(fault==Fault.DRIFT && n==3){
                        // Both copies change identically. Only the cross-round comparison can detect it.
                        assertEquals(1,admin.executeUpdate("UPDATE fixture.orders SET state=3 WHERE id=1"));
                        assertEquals(1,admin.executeUpdate("UPDATE replica.orders SET state=3 WHERE id=1"));
                    }
                    Connection c=DriverManager.getConnection(url,user,password);
                    try(var s=c.createStatement()){
                        if(fault==Fault.SHADOW && n==1){
                            s.execute("CREATE TEMPORARY TABLE orders(id INT PRIMARY KEY,created_at DATETIME(6),state INT) ENGINE=InnoDB");
                            admin.execute("REVOKE CREATE TEMPORARY TABLES ON fixture.* FROM 'reader'@'%'");
                        }
                        if(fault==Fault.DISCONNECT && n==2){
                            try(var r=s.executeQuery("SELECT CONNECTION_ID()")){
                                assertTrue(r.next());admin.execute("KILL CONNECTION "+r.getLong(1));
                            }
                        }
                        return c;
                    }catch(Throwable failure){c.close();throw new AssertionError(failure);}
                });
            assertEquals(1,code,err::toString);
            var result=new ObjectMapper().readTree(out.toString()).required("dualCompare");
            assertNotEquals("MATCH",result.path("resultEquality").asText());
            assertFalse(result.path("readVerdict").asText().contains("GAIN"));
            if(fault==Fault.DRIFT){
                assertEquals(4,opened.get());
                assertTrue(result.required("reasonCodes").toString().contains("SOURCE_RESULT_MISMATCH"),result::toString);
                admin.execute("UPDATE fixture.orders SET state=1 WHERE id=1");
                admin.execute("UPDATE replica.orders SET state=1 WHERE id=1");
            }else{
                assertEquals(2,opened.get());
                assertFalse(result.required("reasonCodes").toString().contains("TARGET_NOT_READ_ONLY"),result::toString);
            }
            awaitClosed(admin);
        }
    }

    /** COM_QUIT and KILL are asynchronous on the server; only poll metadata, never retry a query. */
    public static void awaitClosed(Statement admin)throws SQLException{
        long until=System.nanoTime()+2_000_000_000L;
        do{
            try(var r=admin.executeQuery("SELECT COUNT(*) FROM performance_schema.threads WHERE PROCESSLIST_USER='reader'")){
                assertTrue(r.next());
                if(r.getInt(1)==0)return;
            }
            java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L);
        }while(System.nanoTime()<until);
        fail("reader still connected after cleanup");
    }
}
