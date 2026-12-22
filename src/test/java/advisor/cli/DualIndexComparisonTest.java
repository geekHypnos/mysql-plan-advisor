package advisor.cli;

import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DualIndexComparisonTest {
    @TempDir Path dir;
    final List<String> urls=new ArrayList<>();
    String report;
    int run(String sql,String... options)throws Exception {
        var path=Files.writeString(dir.resolve("q"),sql);
        var args=new ArrayList<>(List.of("compare","--isolated-readonly","--auto-optimize","--url","jdbc:mysql://localhost:3306/base",
            "--sql-file",path.toString(),"--user","reader","--password-stdin","--format","json"));
        args.addAll(List.of(options));
        var out=new StringWriter();
        int rc=Main.run(args.toArray(String[]::new),new StringReader("secret\n"),new PrintWriter(out,true),new PrintWriter(out,true),
            (url,user,p)->{
                urls.add(url);assertEquals("secret",p);
                if(urls.size()==2)throw new SQLException("secret");
                return mock(Connection.class,(o,m,a)->null);
            });
        report=out.toString();
        return rc;
    }
    static final String SQL="SELECT id FROM orders WHERE state=1";
    static final String[] OPT={"--index-schema","replica","--expect-index","idx"};
    @Test void localRejections()throws Exception{
        assertEquals(2,run(SQL,"--index-schema","replica"));
        for(String name:List.of("BASE","other/db","a?x","a,b","x".repeat(65)))
            assertEquals(2,run(SQL,"--index-schema",name,"--expect-index","idx"));
        for(String sql:List.of("SELECT * FROM orders",SQL+";"+SQL,SQL+" FOR UPDATE",SQL.replace("1","?"),
            SQL.replace("orders","base.orders"),SQL+" ".repeat(70000)))
            assertEquals(1,run(sql,OPT),sql.substring(0,15));
        assertEquals(2,run(SQL,"--index-schema","replica","--expect-index","idx","--auto-shape","join"));
        assertEquals(1,run(SQL,"--index-schema","replica","--expect-index","idx","--save-json",dir.toString()));
        assertTrue(urls.isEmpty());
    }
    @Test void secondOpenFails()throws Exception{
        assertEquals(1,run(SQL,OPT));
        assertEquals(List.of("jdbc:mysql://localhost:3306/base","jdbc:mysql://localhost:3306/replica"),urls);
        assertFalse(report.contains("secret"));
    }
    static <T>T mock(Class<T> type,java.lang.reflect.InvocationHandler handler){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},handler));
    }
    @Test void blockedCancelCannotPreventEitherAbort()throws Exception{
        var release=new CountDownLatch(1);var aborted=new CountDownLatch(2);
        var s=mock(Statement.class,(o,m,a)->{if(m.getName().equals("getQueryTimeout"))return 0;if(Set.of("cancel","execute").contains(m.getName()))release.await();return null;});
        var c=mock(Connection.class,(o,m,a)->switch(m.getName()){
            case "createStatement" -> s;
            case "abort" -> {aborted.countDown();yield null;}
            default -> null;
        });
        try{
            assertThrows(SQLTimeoutException.class,()->WorkloadDeadline.pair(System.nanoTime()+300_000_000L,()->c,()->c,
                (a,b)->b.createStatement().execute("SELECT 1")));
            assertTrue(aborted.await(2,TimeUnit.SECONDS));
        }finally{release.countDown();}
    }

    @Test void lateSecondConnectionIsDiscarded()throws Exception{
        var release=new CountDownLatch(1);var closed=new CountDownLatch(2);
        var c=mock(Connection.class,(o,m,a)->{if(m.getName().equals("close"))closed.countDown();return null;});
        try{
            assertThrows(SQLTimeoutException.class,()->WorkloadDeadline.pair(System.nanoTime()+300_000_000L,
                ()->c,()->{try{release.await();}catch(InterruptedException e){throw new SQLException();}return c;},
                (a,b)->{throw new AssertionError("late connection used");}));
        }finally{release.countDown();}
        assertTrue(closed.await(2,TimeUnit.SECONDS));
    }
    @Test void cleanupFailureCannotPublishSuccess(){
        var c=mock(Connection.class,(o,m,a)->{if(m.getName().equals("close"))throw new SQLException();return null;});
        assertThrows(WorkloadDeadline.CleanupFailure.class,()->WorkloadDeadline.pair(System.nanoTime()+2_000_000_000L,
            ()->c,()->c,(a,b)->"success"));
    }
    @Test void privateReportDoesNotFollowSymlinks()throws Exception{
        var path=dir.resolve("new");var link=Files.createSymbolicLink(dir.resolve("link"),path);
        assertEquals(1,run(SQL,"--index-schema","replica","--expect-index","idx","--save-json",link.toString()));
        assertFalse(Files.exists(path));assertTrue(urls.isEmpty());
    }
}
