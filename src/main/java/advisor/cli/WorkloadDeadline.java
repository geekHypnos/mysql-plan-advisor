package advisor.cli;

import advisor.core.VerificationConnectionFactory;
import java.lang.reflect.*;
import java.sql.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** One physical connection per task. All tasks in a batch receive the same monotonic deadline. */
final class WorkloadDeadline {
    interface Action<T>{T apply(Connection c)throws Exception;}
    interface PairAction<T>{T apply(Connection a,Connection b)throws Exception;}
    private boolean paired,expanded;
    private final long end;
    private volatile boolean expired;
    private final AtomicReference<Connection> owned=new AtomicReference<>();
    private volatile Statement active;
    private final Budget budget;
    private WorkloadDeadline(long end,Budget budget){this.end=end;this.budget=budget;}

    /** Serial reservation test; actual debits happen only at executeQuery, including failed attempts. */
    static final class Budget {
        static final int TEMPLATE=36,BATCH=180;
        final long deadline;
        private final int available;
        private java.util.List<String> business=java.util.List.of();
        private int slot;
        private volatile int executions,requests,counters,plans,dateChecks;
        Budget(long end,long now,int remaining){
            deadline=now+Math.min(TimeUnit.SECONDS.toNanos(24),end-now);
            available=Math.min(TEMPLATE,remaining);
        }
        int remaining(){return available-executions;}
        int executions(){return executions;}
        int requests(){return requests;}
        String blocked(long now){
            if(remaining()<18)return "EXECUTION_LIMIT";
            return deadline-now<TimeUnit.SECONDS.toNanos(5)?"INSUFFICIENT_TIME":null;
        }
        void start(java.util.List<String> statements){business=statements;slot=0;}
        void submit(String sql)throws SQLException{
            if(sql!=null && business.contains(sql)){
                if(remaining()<=0 || slot>=18)throw new SQLException("Execution limit");
                executions++;slot++;
            }else if(sql!=null && sql.contains("events_statements_history"))counters++;
            else if(sql!=null && sql.startsWith("EXPLAIN "))plans++;
            else if(sql!=null && sql.startsWith("SELECT 1 FROM ") && sql.contains("LAST_DAY("))dateChecks++;
            requests++;
        }
        void report(com.fasterxml.jackson.databind.node.ObjectNode group){
            group.put("businessExecutions",executions).put("remainingExecutions",remaining()).put("jdbcRequests",requests)
                 .put("counterRequests",counters).put("explainRequests",plans).put("dateChecks",dateChecks)
                 .put("metadataAndSessionRequests",requests-executions-counters-plans-dateChecks);
        }
    }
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
                    if(expanded && method.getName().startsWith("execute")){
                        long seconds=TimeUnit.NANOSECONDS.toSeconds(end-System.nanoTime());
                        if(seconds<1)throw timeout();
                        stmt.setQueryTimeout((int)Math.min(5,seconds));
                        check();
                    }
                    if(paired && method.getName().startsWith("execute")){
                        int seconds=stmt.getQueryTimeout();
                        if(seconds==0 || seconds>5)stmt.setQueryTimeout(5);
                        check();
                    }
                    if(budget!=null && method.getName().startsWith("execute")){
                        String sql=args!=null && args.length>0 && args[0] instanceof String text?text:
                                a!=null && a.length>0 && a[0] instanceof String prepared?prepared:null;
                        budget.submit(sql);
                        try{return invoke(stmt,method,args);}
                        catch(SQLException e){
                            if(e instanceof SQLTimeoutException || e.getErrorCode()==3024)discard();
                            throw e;
                        }
                    }
                    return invoke(stmt,method,args);
                });
            }
            return value;
        });
    }
    static <T>T run(long end,VerificationConnectionFactory factory,Action<T> action)throws Exception{
        return run(end,factory,action,null);
    }
    static <T>T run(long end,VerificationConnectionFactory factory,Action<T> action,Budget budget)throws Exception{
        return run(end,factory,action,budget,false);
    }
    static <T>T run(long end,VerificationConnectionFactory factory,Action<T> action,Budget budget,boolean expanded)throws Exception{
        var gate=new WorkloadDeadline(end,budget);gate.expanded=expanded;gate.check();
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

    private <T>T withOwned(VerificationConnectionFactory factory,Action<T> work)throws Exception{
        paired=true;
        check();
        var c=factory.open();
        owned.set(c);
        try{check();return work.apply(gated(c));}
        finally{
            if(expired || end-System.nanoTime()<=0)discard();
            else try{c.close();owned.compareAndSet(c,null);}
            catch(SQLException failure){discard();throw new CleanupFailure();}
        }
    }
    static final class CleanupFailure extends SQLException{}
    static <T>T pair(long end,VerificationConnectionFactory first,VerificationConnectionFactory second,
                    PairAction<T> work)throws Exception{
        var left=new WorkloadDeadline(end,null);
        var right=new WorkloadDeadline(end,null);
        var job=new FutureTask<T>(()->left.withOwned(first,a->right.withOwned(second,b->work.apply(a,b))));
        Thread.startVirtualThread(job);
        try{return job.get(Math.max(0,end-System.nanoTime()),TimeUnit.NANOSECONDS);}
        catch(TimeoutException e){left.discard();right.discard();throw timeout();}
        catch(InterruptedException e){
            left.discard();right.discard();Thread.currentThread().interrupt();throw new SQLException("Interrupted","HY008");
        }catch(ExecutionException e){
            if(e.getCause() instanceof Exception ex)throw ex;
            if(e.getCause() instanceof Error error)throw error;
            throw new IllegalStateException(e.getCause());
        }
    }
}
