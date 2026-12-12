package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** Explicit disposable DDL replay. Never accepts a DSN, an existing container, source SQL samples or shell commands. */
final class ScratchDdl {
    static final Set<String> VERSIONS=Set.of("8.0.20","8.0.44");
    private static final String ID="[a-z][a-z0-9_]{0,63}",TYPE="(?:tinyint|smallint|int|integer|bigint|date|datetime|varchar\\([1-9][0-9]{0,2}\\))";
    private static final String COL=ID+" +"+TYPE+"(?: +not +null)?(?: +primary +key)?";
    private static final String KEYS="\\( *"+ID+"(?: *, *"+ID+"){0,7} *\\)";
    private static final String IDX="(?:unique +)?(?:index|key) +"+ID+" *"+KEYS;
    private static final String FK="foreign +key *"+KEYS+" +references +"+ID+" *"+KEYS;
    private static final String ELEM="(?:"+COL+"|"+IDX+"|primary +key *"+KEYS+"|"+FK+")";
    private static final Pattern DDL=Pattern.compile("(?:create +table +"+ID+" *\\( *"+ELEM+"(?: *, *"+ELEM+"){0,31} *\\)(?: +engine *= *innodb)?|alter +table +"+ID+" +add +(?:(?:column +)?"+COL+"|"+IDX+"|"+FK+")) *;?",Pattern.CASE_INSENSITIVE);
    static boolean allowed(String sql){return sql!=null&&sql.length()<=4096&&DDL.matcher(sql.strip().replaceAll("[\\t\\r\\n]+"," ")).matches();}
    private static final Pattern SERVER=Pattern.compile("\\AERROR ([1-9][0-9]{3}) \\(([A-Z0-9]{5})\\) at line 1: [^\\r\\n]*\\z");
    static ObjectNode observation(int exit,String message,int index){
        var n=WorkloadOnline.JSON.createObjectNode().put("statementIndex",index);
        if(exit==0)return n.put("reasonCode","EXECUTED_IN_SCRATCH");
        var match=SERVER.matcher(message.strip());
        if(exit!=1||!match.matches())return n.put("reasonCode","SCRATCH_SESSION_FAILED");
        int errno=Integer.parseInt(match.group(1));String state=match.group(2);
        if(errno==3024||errno==1205||state.equals("HYT00")||state.equals("HYT01"))
            return n.put("reasonCode","SCRATCH_STATEMENT_TIMEOUT");
        if(errno==1317||state.equals("70100")||state.equals("HY008"))
            return n.put("reasonCode","SCRATCH_STATEMENT_INTERRUPTED");
        if(errno==1213||state.equals("40001"))return n.put("reasonCode","SCRATCH_TRANSACTION_ROLLED_BACK");
        if(state.startsWith("08")||state.startsWith("28")||errno>=2000&&errno<3000||Set.of(1044,1045,1142,1143,1227).contains(errno))
            return n.put("reasonCode","SCRATCH_SESSION_FAILED");
        if(errno==1824)n.put("causeCode","REFERENCED_TABLE_UNAVAILABLE");
        return n.put("observedServerError",true).put("basis","DISPOSABLE_MYSQL_DDL_EXECUTION")
                .put("mysqlErrno",errno).put("sqlState",state).put("code",errno==1061?"IDX.001":"ERR.001")
                .put("severity",errno==1061?"L2":"L0").put("reasonCode",errno==1061?"DUPLICATE_INDEX_NAME":"VIRTUAL_BUILD_ERROR");
    }
    private record Reply(int status,String message){}
    private static Reply command(long end,List<String> args,String input)throws IOException,InterruptedException{
        long left=Math.min(30000,TimeUnit.NANOSECONDS.toMillis(end-System.nanoTime()));if(left<=0)throw new IOException("deadline");
        var p=new ProcessBuilder(args).redirectErrorStream(true).start();
        // Drain continuously even after the reporting cap; never expose raw docker/MySQL output.
        var read=new FutureTask<String>(()->{try(var in=p.getInputStream()){var buf=new byte[2048];var out=new ByteArrayOutputStream();
            for(int n;(n=in.read(buf))!=-1;)out.write(buf,0,Math.min(n,8192-out.size()));return out.toString(StandardCharsets.UTF_8);}});
        Thread.startVirtualThread(read);
        try{
            try(var w=p.getOutputStream()){if(input!=null)w.write(input.getBytes(StandardCharsets.UTF_8));}
            if(!p.waitFor(left,TimeUnit.MILLISECONDS))throw new IOException("deadline");
            try{return new Reply(p.exitValue(),read.get(2,TimeUnit.SECONDS));}catch(ExecutionException|TimeoutException failure){throw new IOException("output unavailable");}
        }finally{if(p.isAlive())p.destroyForcibly();}
    }
    private static Reply sql(long end,String name,String user,String sql)throws IOException,InterruptedException{
        return command(end,List.of("docker","exec","-i",name,"mysql","--no-defaults","--protocol=socket","--batch","--skip-column-names","--binary-mode","-u"+user,"scratch"),sql+"\n");
    }
    static ObjectNode run(String version,List<String> ddl){
        if(!VERSIONS.contains(version))throw new IllegalArgumentException("unsupported image");
        var report=WorkloadOnline.JSON.createObjectNode().put("version",version).put("basis","DISPOSABLE_MYSQL_DDL_EXECUTION");
        var rows=report.putArray("steps");
        if(ddl.isEmpty()||ddl.size()>32)return report.put("reasonCode","SCRATCH_BATCH_SIZE_NOT_ADMITTED");
        for(int i=0;i<ddl.size();i++)if(!allowed(ddl.get(i)))return report.put("reasonCode","SCRATCH_DDL_NOT_ADMITTED").put("statementIndex",i);
        var name="mpa-probe-"+UUID.randomUUID();long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(160);
        String id=null;boolean createUncertain=true;
        try{
            var start=command(end,List.of("docker","create","--name",name,"--label","com.mysql-plan-advisor.owner="+name,"--pull=never","--network=none","--memory=1g","--cpus=2",
                    "--pids-limit=256","--tmpfs","/var/lib/mysql:rw,size=512m","--platform",version.equals("8.0.20")?"linux/amd64":nativePlatform(),
                    "-e","MYSQL_ALLOW_EMPTY_PASSWORD=yes","-e","MYSQL_DATABASE=scratch","mysql:"+version,"--skip-networking","--local-infile=0"),null);
            if(start.status!=0){createUncertain=false;return report.put("reasonCode","SCRATCH_CREATE_FAILED");}
            id=start.message.strip();if(!id.matches("[0-9a-f]{64}")){id=null;throw new IOException("container identity");}createUncertain=false;
            if(command(end,List.of("docker","start",id),null).status!=0)return report.put("reasonCode","SCRATCH_START_FAILED");
            for(;;){
                var ready=command(end,List.of("docker","exec",id,"cat","/proc/1/comm"),null);
                if(ready.status==0&&ready.message.strip().equals("mysqld")){
                    var identity=sql(end,id,"root","SELECT VERSION()");
                    if(identity.status==0){
                        if(!identity.message.strip().equals(version))return report.put("reasonCode","SCRATCH_VERSION_MISMATCH");
                        break;
                    }
                }
                Thread.sleep(400);
            }
            if(sql(end,id,"root","CREATE USER 'reviewer'@'localhost'; GRANT CREATE,ALTER,INDEX,REFERENCES,INSERT ON scratch.* TO 'reviewer'@'localhost';").status!=0)
                return report.put("reasonCode","SCRATCH_SESSION_FAILED");
            for(int i=0;i<ddl.size();i++){
                var r=sql(end,id,"reviewer",ddl.get(i).strip().replaceAll("[\\t\\r\\n]+"," "));var step=observation(r.status,r.message,i);rows.add(step);
                if(r.status!=0)return report.put("reasonCode",step.has("code")?"STOPPED_ON_SERVER_ERROR":step.path("reasonCode").asText());
            }
            return report.put("reasonCode","SCRATCH_BATCH_COMPLETED");
        }catch(IOException failure){return report.put("reasonCode","SCRATCH_UNAVAILABLE_OR_TIMEOUT");}
        catch(InterruptedException stop){Thread.currentThread().interrupt();return report.put("reasonCode","SCRATCH_INTERRUPTED");}
        finally{
            boolean interrupted=Thread.interrupted();
            try{
                long cleanupEnd=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
                if(createUncertain){
                    var check=command(cleanupEnd,List.of("docker","inspect","--type=container","--format",
                            "{{.Id}} {{index .Config.Labels \"com.mysql-plan-advisor.owner\"}}",name),null);
                    String[] fields=check.message.strip().split(" ");
                    if(check.status==0&&fields.length==2&&fields[0].matches("[0-9a-f]{64}")&&fields[1].equals(name))id=fields[0];
                    else report.put("cleanup","UNCONFIRMED").put("cleanupContainer",name);
                }
                if(id!=null){
                    if(command(cleanupEnd,List.of("docker","rm","-f","-v",id),null).status!=0)report.put("cleanup","FAILED").put("cleanupContainer",name);
                    else report.put("cleanup","REMOVED");
                }
            }catch(IOException|InterruptedException failure){report.put("cleanup","UNCONFIRMED").put("cleanupContainer",name);if(failure instanceof InterruptedException)interrupted=true;}
            finally{if(interrupted)Thread.currentThread().interrupt();}
        }
    }
    private static String nativePlatform(){return Set.of("aarch64","arm64").contains(System.getProperty("os.arch"))?"linux/arm64":"linux/amd64";}
}
