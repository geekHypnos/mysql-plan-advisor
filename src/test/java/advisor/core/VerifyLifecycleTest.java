package advisor.core;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class VerifyLifecycleTest {
    final List<String> events=new CopyOnWriteArrayList<>();
    String version="8.0.32",tree="-> Scan (actual time=0..1 rows=1 loops=1)",fail="";
    final CountDownLatch entered=new CountDownLatch(1),released=new CountDownLatch(1);
    boolean block,stallCancel;
    final CountDownLatch unblockCancel=new CountDownLatch(1);
    static <T>T proxy(Class<T> c,InvocationHandler handler){return c.cast(Proxy.newProxyInstance(c.getClassLoader(),new Class[]{c},handler));}
    Connection open(){
        events.add("open");
        return proxy(Connection.class,(p,m,a)->switch(m.getName()){
            case "createStatement" -> stmt();
            case "abort","close" -> {events.add(m.getName());released.countDown();yield null;}
            default -> throw new AssertionError(m);});
    }
    Statement stmt(){return proxy(Statement.class,(p,m,a)->{
        String op=m.getName();events.add(op);
        if(op.equals(fail))throw new SQLException("injected");
        return switch(op){
            case "execute","executeUpdate" -> {events.add((String)a[0]);yield op.equals("execute")?false:0;}
            case "setQueryTimeout" -> {events.add("seconds="+a[0]);yield null;}
            case "cancel" -> {if(stallCancel)unblockCancel.await();released.countDown();yield null;}
            case "close" -> null;
            case "executeQuery" -> {
                String sql=(String)a[0];events.add(sql);boolean info=sql.startsWith("SELECT VERSION()");
                if(!info){entered.countDown();if(block)released.await(5,TimeUnit.SECONDS);}
                boolean[] first={true};
                yield proxy(ResultSet.class,(r,rm,args)->switch(rm.getName()){
                    case "next" -> {boolean b=first[0];first[0]=false;yield b;}
                    case "getString" -> info?((int)args[0]==1?version:"MySQL Community Server - GPL"):tree;
                    case "close" -> null;default -> throw new AssertionError(rm);});
            }
            default -> throw new AssertionError(m);};
    });}
    RuntimeAnalysis run(String sql,long ms)throws Exception{return new MysqlAdvisor().explainAnalyze(this::open,sql,new VerifyOptions(10,100,1000,ms));}
    @Test void rejectsBeforeOpen(){assertThrows(IllegalArgumentException.class,()->run("delete from t",100));assertTrue(events.isEmpty());}
    @Test void usesOneTimedStatement()throws Exception{
        assertNotNull(run("select 1",1001).plan());
        assertTrue(events.contains("seconds=2"));assertTrue(events.contains("SET SESSION max_execution_time=1001"));
        assertEquals(List.of("EXPLAIN ANALYZE FORMAT=TREE select 1"),events.stream().filter(s->s.startsWith("EXPLAIN")).toList());
        assertEquals("close",events.getLast());
    }
    @Test void setupOrVersionErrorSkipsExecution(){
        for(String f:List.of("version","execute","setQueryTimeout")){
            version=f.equals("version")?"8.0.17":"8.0.32";fail=f;events.clear();
            assertThrows(SQLException.class,()->run("select 1",1000));assertFalse(events.stream().anyMatch(s->s.startsWith("EXPLAIN")));assertEquals("close",events.getLast());
        }
    }
    @Test void invalidTreeCloses(){tree="bad";assertThrows(IllegalArgumentException.class,()->run("select 1",1000));assertEquals("close",events.getLast());}
    @Test void timeoutAndFailedCancelDiscardConnection(){block=true;fail="cancel";
        assertThrows(SQLTimeoutException.class,()->run("select 1",100));assertTrue(events.containsAll(List.of("cancel","abort")));assertEquals(1,Collections.frequency(events,"open"));
    }
    @Test void blockedCancelDoesNotPreventAbortOrCallerReturn()throws Exception{
        block=true;stallCancel=true;
        var result=new FutureTask<>(()->assertThrows(SQLTimeoutException.class,()->run("select 1",150)));
        Thread.startVirtualThread(result);
        try {
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            result.get(2,TimeUnit.SECONDS);
            assertTrue(events.containsAll(List.of("cancel","abort")));
            assertEquals(1,Collections.frequency(events,"open"));
        } finally {unblockCancel.countDown();}
    }
    @Test void interruptCancelsAndPreservesFlag()throws Exception{
        block=true;var interrupted=new AtomicBoolean();
        var t=Thread.startVirtualThread(()->{try{run("select 1",5000);}catch(Exception e){interrupted.set(Thread.currentThread().isInterrupted());}});
        assertTrue(entered.await(2,TimeUnit.SECONDS));t.interrupt();t.join(2000);
        assertFalse(t.isAlive());assertTrue(interrupted.get());assertTrue(events.contains("cancel"));
    }
}
