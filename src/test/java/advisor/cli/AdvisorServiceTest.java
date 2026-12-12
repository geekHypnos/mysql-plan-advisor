package advisor.cli;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.file.*;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;

class AdvisorServiceTest {
    @TempDir Path dir;
    final String key=UUID.randomUUID().toString();
    final StringWriter audit=new StringWriter();
    final HttpClient http=HttpClient.newHttpClient();
    String url;
    private HttpRequest request(String path,String token,String body){
        var b=HttpRequest.newBuilder(URI.create(url+path)).timeout(java.time.Duration.ofSeconds(8));
        if(token!=null)b.header("Authorization","Bearer "+token);
        if(body!=null)b.header("Content-Type","text/plain").POST(HttpRequest.BodyPublishers.ofString(body));
        return b.build();
    }
    private String call(String path,String token,String body,int code)throws Exception{
        var r=http.send(request(path,token,body),HttpResponse.BodyHandlers.ofString());
        assertEquals(code,r.statusCode(),r.body());assertFalse(r.body().contains("secret"));return r.body();
    }
    private AdvisorService start(int limit,Main.Connector connector)throws Exception{
        Files.writeString(dir.resolve("report.json"),"""
                {"items":[{"checksum":"AB","calls":5,"totalSeconds":20,"_private":{"sourceSql":"secret"},
                   "findings":[{"code":"COL.001","advice":"secret","locations":[{"path":"root/table"}]}],
                   "optimization":{"decision":{"status":"NO_GAIN"},"baseline":{"rowsExaminedMedian":42},
                   "candidates":[{"id":"C1","serverMsMedian":1.5,"sql":"secret"}]}}]}
                """);
        var cfg=Files.writeString(dir.resolve("config.json"),"""
                {"version":1,"instances":[{"id":"shop","tokenEnv":"SHOP_TOKEN","report":"report.json"},
                  {"id":"orders","tokenEnv":"OTHER_TOKEN","report":"report.json","digest":"digest.json",
                   "targetProfile":"profile.json","passwordEnv":"QA_PW"}]}
                """);
        if(!Files.exists(dir.resolve("profile.json"))){
            var doc=SlowLogCommand.JSON.readTree(cfg.toFile());
            var item=(com.fasterxml.jackson.databind.node.ObjectNode)doc.at("/instances/1");
            item.remove(List.of("digest","targetProfile","passwordEnv"));
            Files.writeString(cfg,doc.toString());
        }
        var env=Map.of("SHOP_TOKEN",key,"OTHER_TOKEN",key+"X","QA_PW","secret");
        var service=AdvisorService.start(cfg,0,limit,env::get,connector,new PrintWriter(audit,true));
        url="http://127.0.0.1:"+service.port();
        return service;
    }
    @Test void authRedactionAndOfflineReview()throws Exception{
        try(var service=start(10,(u,n,p)->{throw new AssertionError("unexpected JDBC");})){
            assertTrue(call("/",null,null,200).contains("MySQL"));
            call("/api/shop/report",null,null,401);call("/api/shop/report","wrong",null,401);
            assertFalse(call("/api/instances",key,null,200).contains("orders"));
            call("/api/orders/report",key,null,403);
            var report=call("/api/shop/report",key,null,200);
            for(String required:List.of("COL.001","NO_GAIN","42","1.5","root/table"))assertTrue(report.contains(required),report);
            assertTrue(call("/api/shop/audit",key,"select * from secret",200).contains("COL.001"));
            call("/api/shop/analyze",key,"jdbc:mysql://secret",400);
            call("/api/shop/analyze",key,"",403);
            call("/api/shop/audit",key,"x".repeat(40001),413);
        }
        assertFalse(audit.toString().contains("secret"));assertFalse(audit.toString().contains(key));assertTrue(audit.toString().contains("shop"));
    }
    @Test void perInstanceLimit()throws Exception{
        try(var service=start(1,(u,n,p)->null)){
            call("/api/shop/report",key,null,200);
            call("/api/shop/report",key,null,429);
            call("/api/orders/report",key+"X",null,200);
        }
    }
    @Test void cancelOwnedAnalysisAndRejectConcurrentRequest()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        String sql="SELECT id FROM t WHERE id=1";
        Files.writeString(dir.resolve("digest.json"),"""
            {"classes":[{"attribute":"fingerprint","checksum":"AB","query_count":2,"fingerprint":"select ?",
             "metrics":{"Query_time":{"sum":"3"}},"example":{"query":"SELECT id FROM t WHERE id=1"}}]}
            """);
        Files.writeString(dir.resolve("profile.json"),"""
            {"url":"jdbc:mysql://localhost/fixture","user":"reader","sourceSchema":"fixture",
             "samples":{"AB":{"schema":"fixture","sha256":"%s"}}}
            """.formatted(WorkloadTarget.sha(sql)));
        try(var service=start(20,(u,n,p)->{
            assertEquals("secret",p);assertEquals("jdbc:mysql://localhost/fixture",u);
            entered.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException ex){Thread.currentThread().interrupt();}
            throw new java.sql.SQLException("secret");
        })){
            var task=http.sendAsync(request("/api/orders/analyze",key+"X",""),HttpResponse.BodyHandlers.ofString());
            assertTrue(entered.await(3,TimeUnit.SECONDS));
            call("/api/orders/analyze",key+"X","",409);
            call("/api/orders/cancel",key,"",403);
            call("/api/orders/cancel",key+"X","",202);
            assertEquals(409,task.get(3,TimeUnit.SECONDS).statusCode());
        }finally{release.countDown();}
    }
}
