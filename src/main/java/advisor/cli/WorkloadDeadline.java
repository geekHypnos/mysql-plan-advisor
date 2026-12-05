package advisor.cli;

import advisor.core.VerificationConnectionFactory;
import java.lang.reflect.*;
import java.sql.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** One physical connection per task. All tasks in a batch receive the same monotonic deadline. */
final class WorkloadDeadline {
    interface Action<T>{T apply(Connection c)throws Exception;}
    private final long end;
    private volatile boolean expired;
    private final AtomicReference<Connection> owned=new AtomicReference<>();
    private volatile Statement active;
    private WorkloadDeadline(long end){this.end=end;}
    private static SQLTimeoutException timeout(){return new SQLTimeoutException("Workload deadline reached");}
    private void check()throws SQLTimeoutException{if(expired || end-System.nanoTime()<=0)throw timeout();}
    private void discard(){
        expired=true;
        var stmt=active;
        if(stmt!=null)Thread.startVirtualThread(()->{try{stmt.cancel();}catch(SQLException ignored){}});
        var c=owned.getAndSet(null);
        if(c!=null)Thread.startVirtualThread(()->{try{c.abort(Runnable::run);}catch(SQLException ignored){}
            finally{try{c.close();}catch(SQLException ignored){}}});
    }
    private Object invoke(Object obj,Method m,Object[] args)throws Throwable{
        try{return m.invoke(obj,args);}catch(InvocationTargetException ex){throw ex.getCause();}
    }
    private Connection gated(Connection c){
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(o,m,a)->{
            check();
            Object value=invoke(c,m,a);
            if(value instanceof Statement stmt){
                Class<?> iface=stmt instanceof PreparedStatement?PreparedStatement.class:Statement.class;
                return Proxy.newProxyInstance(iface.getClassLoader(),new Class<?>[]{iface},(proxy,method,args)->{
                    active=stmt;check(); // publish before admission; cancellation never waits for this driver's return
                    return invoke(stmt,method,args);
                });
            }
            return value;
        });
    }
    static <T>T run(long end,VerificationConnectionFactory factory,Action<T> action)throws Exception{
        var gate=new WorkloadDeadline(end);gate.check();
        var job=new FutureTask<T>(()->{
            gate.check();Connection c=factory.open();gate.owned.set(c);
            try{gate.check();return action.apply(gate.gated(c));}
            finally{
                if(gate.expired || end-System.nanoTime()<=0)gate.discard();
                else try{c.close();}finally{gate.owned.compareAndSet(c,null);}
            }
        });
        Thread.startVirtualThread(job);
        try{return job.get(Math.max(0,end-System.nanoTime()),TimeUnit.NANOSECONDS);}
        catch(TimeoutException e){gate.discard();throw timeout();}
        catch(InterruptedException e){gate.discard();Thread.currentThread().interrupt();throw new SQLException("Workload interrupted","HY008",e);}
        catch(ExecutionException e){if(e.getCause() instanceof Exception ex)throw ex;
            if(e.getCause() instanceof Error error)throw error;throw new IllegalStateException(e.getCause());}
    }
}
