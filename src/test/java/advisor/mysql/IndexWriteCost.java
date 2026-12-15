package advisor.mysql;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import static advisor.mysql.WorkloadReleaseIT.M;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic writer only; no report, caller or CLI can supply SQL. */
final class IndexWriteCost {
    static final int WARM=100,N=1000;
    enum Track {
        DATE_INSERT(0,"INSERT INTO orders VALUES (?, '2025-01-01')"),
        DATE_UPDATE(0,"UPDATE orders SET created_at='2025-01-01' WHERE id=?"),
        GROUP_INSERT(214,"INSERT INTO g_scale VALUES (?,200000,0,1,0)"),
        GROUP_UPDATE(214,"UPDATE g_scale SET tenant_id=200000 WHERE id=?"),
        CONTROL(214,"UPDATE g_scale SET amount=500 WHERE id=?");
        final int id,size;
        final String sql,table,key;
        Track(int id,String sql){
            this.id=id;this.sql=sql;size=id==0?50000:100000;
            table=id==0?"orders":"g_scale";key=id==0?"orders.created_at":"g_scale.tenant_id";
        }
        int offset(){return sql.startsWith("INSERT")?size:0;}
    }
    static ObjectNode measure(long[] ns,long elapsed){
        if(ns.length!=N||elapsed<=0)throw new IllegalArgumentException();
        var result=M.createObjectNode().put("success",N).put("failed",0).put("errorRate",0)
            .put("warmup",WARM).put("elapsedNs",elapsed).put("singleWriterTps",N*1e9/elapsed);
        result.set("latencyNs",M.valueToTree(ns));
        long[] sorted=ns.clone();Arrays.sort(sorted);
        if(sorted[0]<=0)throw new IllegalArgumentException();
        for(int p:List.of(50,95,99))result.put("p"+p+"Ms",sorted[(p*N+99)/100-1]/1e6);
        return result;
    }
    static int flags(double base,double after,double p,double q){
        if(!(base>0&&after>0&&p>0&&q>0))return -1;
        return (after*10<=base*9?1:0)|(q*5>=p*6 && q-p>=1?2:0);
    }
    static String status(int a,int b){
        if(a<0||b<0)return "UNKNOWN";
        return (a&b)!=0?"WRITE_REGRESSION":(a|b)!=0?"MIXED":"NO_CLEAR_REGRESSION";
    }
    static String balance(String read,List<String> writes){
        if(writes.contains("WRITE_REGRESSION"))
            return Set.of("COMBINED_GAIN","INDEX_ONLY").contains(read)?"READ_GAIN_WITH_WRITE_COST":"WRITE_REGRESSION";
        if(writes.isEmpty()||writes.contains("UNKNOWN"))return "WRITE_COST_UNKNOWN";
        return writes.contains("MIXED")?"MIXED":"NO_CLEAR_REGRESSION";
    }
    // Validate each value independently, including untouched rows, not just equality of two clones.
    static String verify(Statement s,Track t)throws Exception{
        var digest=MessageDigest.getInstance("SHA-256");
        int count=0;
        try(var r=s.executeQuery("SELECT * FROM "+t.table+" ORDER BY id")){
            while(r.next()){
                int id=++count,n=id-1;
                boolean added=id>t.size,changed=t.offset()==0&&id<=N+WARM;
                assertEquals(id,r.getInt(1));
                String value;
                if(t.id==0){
                    String date=added||changed?"2025-01-01":n%1000==0?"2024-02-29":"2023-01-01";
                    value=r.getTimestamp(2).toLocalDateTime().toString();
                    assertEquals(date+"T00:00",value);
                }else{
                    value=r.getString(2)+","+r.getString(3)+","+r.getString(4)+","+r.getString(5);
                    int tenant=added||changed&&t==Track.GROUP_UPDATE?200000:n<90000?1:n;
                    int amount=added?0:changed&&t==Track.CONTROL?500:n%100;
                    assertEquals(tenant+","+(added?0:n%10)+",1,"+amount,value);
                }
                digest.update((id+":"+value+"\n").getBytes(StandardCharsets.US_ASCII));
            }
        }
        assertEquals(t.size+(t.offset()>0?N+WARM:0),count);
        return HexFormat.of().formatHex(digest.digest());
    }
    static ObjectNode execute(Connection c,Track t)throws Exception{
        return execute(c,t,M.createObjectNode());
    }
    static ObjectNode execute(Connection c,Track t,ObjectNode progress)throws Exception{
        // Separate watchdog covers a stuck execute, cancel or COMMIT, not just socket reads.
        var timer=new ScheduledThreadPoolExecutor(1,Thread.ofPlatform().daemon().factory());
        timer.setRemoveOnCancelPolicy(true);
        try{return timed(c,t,timer,progress);}
        finally{timer.shutdownNow();}
    }
    static void abort(Connection c){
        Thread.startVirtualThread(()->{try{c.abort(Runnable::run);}catch(SQLException ignored){}});
    }
    static ObjectNode timed(Connection c,Track t,ScheduledExecutorService timer,ObjectNode progress)throws Exception{
        c.setAutoCommit(false);
        try(var st=c.prepareStatement(t.sql)){
            st.setQueryTimeout(5);
            c.setNetworkTimeout(Runnable::run,5000);
            long[] ns=new long[N];
            long start=0,end=0;
            int done=0;
            try{
                for(int i=0;i<WARM+N;i++){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                    if(i==WARM)start=System.nanoTime();
                    st.setInt(1,t.offset()+i+1);
                    var deadline=timer.schedule(()->abort(c),5,TimeUnit.SECONDS);
                    long before=System.nanoTime();
                    if(st.executeUpdate()!=1)throw new SQLException("WRITE_COUNT");
                    if(st.getWarnings()!=null)throw new SQLException("WRITE_WARNING");
                    c.commit();
                    end=System.nanoTime();
                    if(!deadline.cancel(false)||end-before>=5_000_000_000L)throw new SQLTimeoutException();
                    if(i>=WARM)ns[i-WARM]=end-before;
                    done++;
                }
            }catch(Exception failure){
                int success=Math.max(0,done-WARM);
                progress.put("success",success).put("failed",done>=WARM?1:0).put("warmupCompleted",Math.min(done,WARM));
                if(done<WARM)progress.putNull("errorRate");else progress.put("errorRate",1d/(success+1));
                throw failure;
            }
            return measure(ns,end-start).put("firstId",t.offset()+1).put("lastId",t.offset()+N+WARM);
        }
    }
    static ObjectNode side(Statement s,String url,Track t,boolean indexed,String initial)throws Exception{
        var state=M.createObjectNode().put("state",indexed?"K1":"K0");
        String hash=WorkloadIndexIT.cloneData(s,List.of(t.table));
        assertEquals(initial,hash);
        state.put("before",hash);
        if(indexed)s.execute(IndexLabFixture.install(t.key));
        s.execute("ANALYZE TABLE "+t.table);
        IndexExperimentIT.inspectKeys(s,state,indexed?List.of(t.key):List.of(),false);
        s.execute("GRANT INSERT, UPDATE, SELECT(id) ON fixture."+t.table+" TO 'writer'@'%'");
        try(var writer=DriverManager.getConnection(url+"?useServerPrepStmts=true&useAffectedRows=true&socketTimeout=5000&connectTimeout=5000","writer","write-fixture")){
            try(var check=writer.createStatement();var grants=check.executeQuery("SHOW GRANTS")){
                while(grants.next())assertTrue(grants.getString(1).matches("GRANT (USAGE|[A-Z ,()\u0060a-z]+) ON .*")
                    && !grants.getString(1).matches(".*(ALL PRIVILEGES|CREATE|DROP|ALTER|INDEX|GRANT OPTION).*"));
            }
            try{state.setAll(execute(writer,t,state));}
            catch(Exception failure){
                abort(writer);
                state.put("status","UNKNOWN").put("track",t.name());
                M.writeValue(java.nio.file.Path.of("target","index-write-failure.json").toFile(),state);
                throw failure;
            }
        }
        state.put("after",verify(s,t));
        s.execute("REVOKE INSERT, UPDATE, SELECT(id) ON fixture."+t.table+" FROM 'writer'@'%'");
        s.execute("DROP TABLE "+t.table);
        return state;
    }
    static ObjectNode track(Statement s,String url,Track t,String initial)throws Exception{
        var out=M.createObjectNode().put("track",t.name()).put("id",t.id);
        var runs=out.putArray("runs");
        int[] signal=new int[2];
        String digest=null;
        for(int i=0;i<2;i++){
            var pair=runs.addObject();
            var states=pair.putArray("states");
            for(boolean indexed:List.of(i==1,i==0)){
                var sample=side(s,url,t,indexed,initial);
                if(digest!=null)assertEquals(digest,sample.get("after").asText());
                digest=sample.get("after").asText();
                states.add(sample);
            }
            var a=states.get(i);var b=states.get(1-i);
            double base=a.get("singleWriterTps").asDouble(),after=b.get("singleWriterTps").asDouble();
            double p=a.get("p95Ms").asDouble(),q=b.get("p95Ms").asDouble();
            signal[i]=flags(base,after,p,q);
            pair.put("tpsLoss",(base-after)/base).put("p95Rise",(q-p)/p).put("p95DeltaMs",q-p);
        }
        return out.put("status",status(signal[0],signal[1]));
    }
    static void run(Statement s,String url,ObjectNode report,StringBuilder text)throws Exception{
        s.execute("CREATE USER 'writer'@'%' IDENTIFIED BY 'write-fixture'");
        var writes=report.putArray("writes");
        for(var t:Track.values()){
            String hash=null;
            for(var group:report.path("groups"))if(group.get("id").asInt()==t.id)hash=group.at("/orders/0/0/dataSha256").asText();
            String initial=Objects.requireNonNull(hash);
            long started=System.nanoTime();
            var result=assertTimeoutPreemptively(java.time.Duration.ofSeconds(120),()->track(s,url,t,initial));
            result.put("durationNs",System.nanoTime()-started);
            writes.add(result);
            text.append(t.name()).append(" ").append(result.get("status").asText()).append("\n");
        }
        report.put("writeOverhead","SINGLE_WRITER_TMPFS").put("productionTps","UNKNOWN")
            .put("controlRegression",writes.get(4).get("status").asText().equals("WRITE_REGRESSION"));
        for(var row:report.get("cases")){
            var statuses=new ArrayList<String>();
            for(var w:writes)if(w.get("id").equals(row.get("id"))&&!w.get("track").asText().equals("CONTROL"))
                statuses.add(w.get("status").asText());
            ((ObjectNode)row).put("tradeoff",balance(row.at("/decision/readVerdict").asText(),statuses));
        }
    }
}
