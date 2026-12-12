package advisor.cli;

import advisor.workload.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sun.net.httpserver.*;
import picocli.CommandLine.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import static advisor.cli.SlowLogCommand.*;

/** Loopback only. Reports are projected by allowlist. No request field can select a file, URL or password. */
final class AdvisorService implements AutoCloseable {
    @Command(name="serve",mixinStandardHelpOptions=true,description="仅监听 127.0.0.1 的授权报告、离线审核和预配置 EXPLAIN。")
    static final class CommandLineEntry implements Callable<Integer>{
        @Option(names="--config",required=true) Path config;
        @Option(names="--port",defaultValue="0") int port;
        @Option(names="--per-minute",defaultValue="60") int limit;
        final Main.Connector connector;
        final PrintWriter out,err;
        CommandLineEntry(Main.Connector c,PrintWriter out,PrintWriter err){connector=c;this.out=out;this.err=err;}
        public Integer call(){
            try(var service=start(config,port,limit,System::getenv,connector,err)){
                out.println("http://127.0.0.1:"+service.port()+"/");out.flush();
                new CountDownLatch(1).await();return 0;
            }catch(InterruptedException stopped){Thread.currentThread().interrupt();return 0;}
            catch(Exception bad){err.println("无法启动本地服务；核对端口、配置和环境变量。");return 2;}
        }
    }
    private record Config(int version,List<Entry> instances){}
    private record Entry(String id,String tokenEnv,String report,String targetProfile,String digest,String passwordEnv,String policy){}
    private static final class Instance {
        final Entry entry;
        final byte[] token;
        final Path report;
        final WorkloadTarget target;
        final WorkloadRanking.Ranking workload;
        final AuditPolicy policy;
        final AtomicReference<Thread> current=new AtomicReference<>();
        long resetAt;int used;
        Instance(Entry e,Path home,Function<String,String> env)throws IOException{
            entry=e;
            String t=env.apply(variable(e.tokenEnv));
            if(t==null||!t.matches("[A-Za-z0-9_~.+=/-]{32,256}"))throw new IllegalArgumentException();
            token=("Bearer "+t).getBytes(StandardCharsets.UTF_8);
            report=home.resolve(e.report).normalize();
            policy=AuditPolicy.read(e.policy==null?null:home.resolve(e.policy));
            if(e.targetProfile!=null||e.digest!=null||e.passwordEnv!=null){
                if(e.targetProfile==null||e.digest==null||variable(e.passwordEnv).equals(e.tokenEnv))throw new IllegalArgumentException();
                target=WorkloadTarget.read(home.resolve(e.targetProfile));
                try(var stream=Files.newInputStream(home.resolve(e.digest))){
                    workload=WorkloadRanking.top(PtDigestReader.read(stream),10);
                }
            }else{target=null;workload=null;}
        }
        static String variable(String name){
            if(name==null||!name.matches("[A-Z][A-Z0-9_]{1,63}"))throw new IllegalArgumentException();
            return name;
        }
        synchronized boolean allow(int limit){
            long now=System.nanoTime();
            if(used==0||now-resetAt>=0){used=0;resetAt=now+TimeUnit.MINUTES.toNanos(1);}
            if(used>=limit)return false;
            used++;return true;
        }
    }
    private final HttpServer http;
    private final ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore capacity=new Semaphore(16);
    private final Map<String,Instance> instances=new TreeMap<>();
    private final int limit;
    private final PrintWriter audit;
    private final Function<String,String> env;
    private final Main.Connector connector;
    static AdvisorService start(Path file,int port,int limit,Function<String,String> env,Main.Connector connector,PrintWriter audit)throws IOException{
        var service=new AdvisorService(file,port,limit,env,connector,audit);
        service.http.start();return service;
    }
    private AdvisorService(Path path,int port,int limit,Function<String,String> env,Main.Connector connector,PrintWriter audit)throws IOException{
        this.limit=limit;this.env=env;this.connector=connector;this.audit=audit;
        Config config=JSON.treeToValue(readSnapshot(path),Config.class);
        if(config.version!=1||config.instances.isEmpty()||config.instances.size()>32||limit<1||limit>600)throw new IllegalArgumentException();
        for(var e:config.instances){
            if(!e.id.matches("[a-z][a-z0-9_-]{0,31}")||instances.containsKey(e.id)||e.report==null)throw new IllegalArgumentException();
            instances.put(e.id,new Instance(e,path.toAbsolutePath().getParent(),env));
        }
        http=HttpServer.create(new InetSocketAddress("127.0.0.1",port),32);
        http.createContext("/",this::handle);http.setExecutor(workers);
    }
    int port(){return http.getAddress().getPort();}
    public void close(){http.stop(0);workers.shutdownNow();}
    private static void send(HttpExchange x,int code,String type,byte[] bytes)throws IOException{
        var headers=x.getResponseHeaders();
        headers.set("Content-Type",type+"; charset=utf-8");
        headers.set("X-Content-Type-Options","nosniff");
        headers.set("Cache-Control","no-store");
        headers.set("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        x.sendResponseHeaders(code,bytes.length);x.getResponseBody().write(bytes);
    }
    private static void reply(HttpExchange x,int code,JsonNode data)throws IOException{
        send(x,code,"application/json",JSON.writeValueAsBytes(data));
    }
    private static void error(HttpExchange x,int code)throws IOException{
        reply(x,code,JSON.createObjectNode().put("status",code));
    }
    private void handle(HttpExchange x)throws IOException{
        try(x){
            if(!capacity.tryAcquire()){error(x,429);return;}
            try{route(x);}
            catch(Exception bad){if(x.getResponseCode()==-1)error(x,400);}
            finally{capacity.release();}
        }
    }
    private void route(HttpExchange x)throws IOException{
        String path=x.getRequestURI().getRawPath();
        String host="127.0.0.1:"+port();
        String origin=x.getRequestHeaders().getFirst("Origin");
        if(!host.equals(x.getRequestHeaders().getFirst("Host"))||origin!=null&&!origin.equals("http://"+host)
                ||x.getRequestURI().getRawQuery()!=null){error(x,403);return;}
        boolean get=x.getRequestMethod().equals("GET");
        if(get && Set.of("/","/app.js","/app.css").contains(path)){
            String asset=path.equals("/")?"index.html":path.substring(1);
            try(var stream=AdvisorService.class.getResourceAsStream("ui/"+asset)){
                send(x,200,path.equals("/")?"text/html":path.endsWith("js")?"text/javascript":"text/css",stream.readAllBytes());
            }
            return;
        }
        var auth=Objects.toString(x.getRequestHeaders().getFirst("Authorization"),"").getBytes(StandardCharsets.UTF_8);
        var allowed=new TreeSet<String>();
        instances.forEach((id,i)->{if(MessageDigest.isEqual(auth,i.token))allowed.add(id);});
        if(allowed.isEmpty()){error(x,401);return;}
        if(get&&path.equals("/api/instances")){reply(x,200,JSON.valueToTree(allowed));return;}
        String[] parts=path.split("/",-1);
        if(parts.length!=4||!parts[1].equals("api")||!allowed.contains(parts[2])){error(x,403);return;}
        String action=parts[3];
        if(!Set.of("audit","report","analyze","cancel").contains(action)){error(x,404);return;}
        var instance=instances.get(parts[2]);
        try{
            if(action.equals("report")?!get:!x.getRequestMethod().equals("POST")){error(x,405);return;}
            if(!action.equals("cancel")&&!instance.allow(limit)){error(x,429);return;}
            byte[] body=x.getRequestBody().readNBytes(40001);
            if(body.length>40000){error(x,413);return;}
            if(!action.equals("audit")&&body.length>0){error(x,400);return;}
            if(action.equals("cancel")){
                Thread task=instance.current.get();
                if(task==null){error(x,404);return;}
                task.interrupt();reply(x,202,JSON.createObjectNode().put("cancellationRequested",true));return;
            }
            if(!instance.current.compareAndSet(null,Thread.currentThread())){error(x,409);return;}
            try{
                JsonNode result;
                switch(action){
                    case "audit" -> result=AuditCommand.inspect(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString(),
                            Set.of(),true,null,instance.policy);
                    case "report" -> result=ReportView.project(readSnapshot(instance.report));
                    default -> {
                        if(instance.target==null){error(x,403);return;}
                        result=analyze(instance);
                    }
                }
                if(Thread.interrupted())error(x,409);else reply(x,200,result);
            }finally{instance.current.compareAndSet(Thread.currentThread(),null);}
        }finally{
            audit.printf("%s instance=%s operation=%s status=%d%n",Instant.now(),parts[2],action,
                    x.getResponseCode()==-1?400:x.getResponseCode());
            audit.flush();
        }
    }
    private JsonNode analyze(Instance i)throws IOException{
        var t=i.target;
        String password=env.apply(i.entry.passwordEnv);
        if(password==null||password.isBlank())throw new IOException();
        ObjectNode result=JSON.valueToTree(new WorkloadAnalyzer().offline(i.workload));
        int exit=WorkloadOnline.run(result,i.workload,t,()->connector.open(t.url(),t.user(),password),false,false,
                System.nanoTime()+TimeUnit.SECONDS.toNanos(30));
        return ReportView.project(result).put("exit",exit);
    }
}
