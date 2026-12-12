package advisor.cli;

import advisor.workload.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.util.concurrent.Callable;
import picocli.CommandLine.*;
import static advisor.cli.SlowLogCommand.*;

@Command(name="watch",mixinStandardHelpOptions=true,description="仅巡检本地聚合窗口；向标准输出发 JSON 告警，不连接数据库。")
final class WatchCommand implements Callable<Integer>{
    @Option(names="--baseline",required=true) Path baseline;
    @Option(names="--current",required=true) Path current;
    @Option(names="--state",required=true) Path state;
    @Option(names="--once") boolean once;
    @Option(names="--interval-seconds",defaultValue="300") int interval;
    @Option(names="--min-calls",defaultValue="10") int minimum;
    @Option(names="--change-pct",defaultValue="20") int pct;
    @Option(names="--mute-until") String muteUntil;
    @Option(names="--ack") String ack;
    private final PrintWriter out,err;
    WatchCommand(PrintWriter out,PrintWriter err){this.out=out;this.err=err;}

    private void tick(Instant mute)throws IOException{
        var old=readSnapshot(baseline);
        var now=readSnapshot(current);
        var changes=WorkloadTrend.compare(old,now,minimum,pct);
        String scope=SlowLog.hash(old.toString()+":"+minimum+":"+pct);
        var status=JSON.createObjectNode().put("watchVersion",1).put("scope",scope);
        var active=status.putObject("active");
        if(Files.exists(state)){
            if(Files.isSameFile(state,current)||Files.isSameFile(state,baseline)||Files.isSymbolicLink(state))throw new IOException();
            var saved=readSnapshot(state);
            if(saved.path("watchVersion").asInt()!=1||!saved.path("active").isObject())throw new IOException();
            if(scope.equals(saved.path("scope").asText()))active.setAll((ObjectNode)saved.path("active"));
        }
        if(ack!=null){
            if(!active.has(ack)||!ack.matches("[0-9A-F]{64}"))throw new IllegalArgumentException();
            active.put(ack,"ACK");
        }
        var report=JSON.createObjectNode().put("asOf",now.path("until").asText());
        var alerts=report.putArray("alerts");
        int muted=0,recovered=0,acknowledged=0;
        for(var change:changes){
            String key=change.path("checksum").asText();
            switch(change.path("status").asText()){
                case "REGRESSION" -> {
                    if("ACK".equals(active.path(key).asText()))acknowledged++;
                    else if(active.has(key))continue;
                    else if(mute!=null && Instant.now().isBefore(mute))muted++;
                    else{alerts.add(change);active.put(key,"SENT");}
                }
                case "STABLE","IMPROVEMENT" -> {if(active.remove(key)!=null)recovered++;}
            }
        }
        report.put("muted",muted).put("recovered",recovered).put("acknowledged",acknowledged);
        var tmp=Files.createTempFile(state.toAbsolutePath().getParent(),".advisor-watch-",".tmp");
        try{
            Files.writeString(tmp,status.toString());
            out.println(report);out.flush();
            if(out.checkError())throw new IOException();
            Files.move(tmp,state,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
    public Integer call(){
        if(interval<10||interval>86400||ack!=null&&!once)return 2;
        try(var channel=FileChannel.open(state.resolveSibling(state.getFileName()+".lock"),
                StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);var lock=channel.tryLock()){
            if(lock==null)throw new IOException();
            Instant mute=muteUntil==null?null:Instant.parse(muteUntil);
            do{
                tick(mute);
                if(!once)Thread.sleep(interval*1000L);
            }while(!once);
            return 0;
        }catch(InterruptedException stop){Thread.currentThread().interrupt();return 1;}
        catch(IOException|RuntimeException failed){
            err.println("巡检中止；检查窗口、基线、独立状态文件、确认标识与锁。");return 2;
        }
    }
}
