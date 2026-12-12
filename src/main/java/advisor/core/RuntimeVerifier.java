package advisor.core;

import java.sql.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

final class RuntimeVerifier {
    private static final Pattern MYSQL_80=Pattern.compile("8\\.0\\.([0-9]{1,4})(?:-commercial)?");

    static String prefix(String version,String comment)throws SQLException {
        // 8.4 is enabled only for the exact distribution and patch exercised by CompatibilityIT.
        if("8.4.4".equals(version) && "MySQL Community Server - GPL".equals(comment))
            return "EXPLAIN ANALYZE FORMAT=TREE ";
        var m=MYSQL_80.matcher(version==null?"":version);
        if(!m.matches() || comment==null || !(comment.equals("MySQL Community Server - GPL") ||
                comment.startsWith("MySQL Enterprise Server - ")))
            throw new SQLFeatureNotSupportedException("Unconfirmed or unsupported MySQL server");
        int patch=Integer.parseInt(m.group(1));
        if(patch<18)throw new SQLFeatureNotSupportedException("MySQL 8.0.18+ required");
        return patch<21?"EXPLAIN ANALYZE ":"EXPLAIN ANALYZE FORMAT=TREE ";
    }

    static RuntimeAnalysis verify(VerificationConnectionFactory factory,ParsedQuery q,VerifyOptions options)throws SQLException{
        rejectInterrupted();
        long ms=options.timeoutMillis();
        Connection c=factory.open();
        var cleanup=new Cleanup(c);
        try(cleanup){
            String prefix;
            try(var setup=c.createStatement()){
                try(var rs=setup.executeQuery("SELECT VERSION(), @@version_comment")){
                    if(!rs.next())throw new SQLException("Missing server identity");
                    prefix=prefix(rs.getString(1),rs.getString(2));
                }
                setup.execute("SET SESSION TRANSACTION READ ONLY");
                setup.execute("SET SESSION max_execution_time="+ms);
            }
            Statement s=c.createStatement();
            try(CloseableSql scope=()->{if(!cleanup.discarded)s.close();}){
                s.setQueryTimeout(Math.toIntExact((ms+999)/1000));
                rejectInterrupted();
                var task=new FutureTask<String>(()->{
                    try(var rs=s.executeQuery(prefix+q.sql())){
                        if(!rs.next())throw new SQLException("Missing runtime TREE");
                        return rs.getString(1);
                    }
                });
                Thread.startVirtualThread(task);
                String tree;
                try{
                    tree=task.get(ms,TimeUnit.MILLISECONDS);
                }catch(InterruptedException e){
                    var error=new SQLException("Runtime verification interrupted","HY008",e);
                    try{cleanup.discard(s,task,error);}finally{Thread.currentThread().interrupt();}
                    throw error;
                }catch(TimeoutException e){
                    var error=new SQLTimeoutException("Runtime verification deadline exceeded",e);
                    cleanup.discard(s,task,error);throw error;
                }catch(ExecutionException e){
                    if(e.getCause() instanceof SQLException sql){
                        if(sql instanceof SQLTimeoutException || "70100".equals(sql.getSQLState()) || sql.getErrorCode()==3024)
                            cleanup.discard(s,task,sql);
                        throw sql;
                    }
                    throw new SQLException("Cannot read runtime plan",e.getCause());
                }
                var plan=TreePlanParser.parse(tree);
                return new RuntimeAnalysis(plan,RuntimeRules.run(plan,options));
            }
        }
    }

    private static void rejectInterrupted()throws SQLException{
        if(Thread.currentThread().isInterrupted())throw new SQLException("Runtime verification interrupted","HY008");
    }

    // A client deadline is not proof that the server stopped. Never retry or
    // return this connection to a pool, even if cancel appears to succeed.
    @FunctionalInterface
    private interface CloseableSql extends AutoCloseable {void close() throws SQLException;}

    private static final class Cleanup implements CloseableSql {
        private static final long GRACE_MS=100;
        final Connection connection;
        boolean discarded;
        Cleanup(Connection connection){this.connection=connection;}
        public void close() throws SQLException {if(!discarded)connection.close();}

        void discard(Statement s,FutureTask<?> query,SQLException original){
            discarded=true; // Transfer ownership: no synchronous statement/connection close on unwind.
            query.cancel(false);
            attempt(s::cancel,original);
            attempt(()->{
                try{connection.abort(Runnable::run);}
                finally{connection.close();}
            },original);
        }

        // Separate daemon virtual threads: abort starts even if cancel never returns.
        // A non-cooperative driver's cleanup may outlive the request; never reuse it.
        private static void attempt(CloseableSql action,SQLException original){
            var job=new FutureTask<Void>(()->{
                try{action.close();}catch(SQLException|RuntimeException e){original.addSuppressed(e);}
                return null;
            });
            Thread.startVirtualThread(job);
            try{job.get(GRACE_MS,TimeUnit.MILLISECONDS);}
            catch(TimeoutException ignored){ /* cleanup continues independently */ }
            catch(InterruptedException e){Thread.currentThread().interrupt();}
            catch(ExecutionException e){original.addSuppressed(e);}
        }
    }
}
