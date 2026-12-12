package advisor.cli;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.*;

/** Explicit operator-supplied executable, never inferred from a digest, profile or PATH. */
final class SoarAdapter {
    private static final String REVISION="c12ae96ca63adac5eda38ca07b6d0fdf33a8552b";
    private static final ObjectMapper JSON=new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final int LIMIT=64*1024;
    static ObjectNode status(String s){return JSON.createObjectNode().put("status",s);}
    static ObjectNode decode(byte[] data)throws IOException{
        if(data.length>LIMIT)throw new IOException();
        var n=JSON.readTree(data);
        if(n==null || !REVISION.equals(n.path("revision").textValue()))throw new IOException();
        String s=n.path("status").asText();
        var findings=n.path("findings");
        if(!Set.of("OK","ENGINE_ERROR","INVALID_INPUT","PARSE_REJECTED","EXPECTED_SINGLE_STATEMENT").contains(s)
                || !findings.isArray() || findings.size()>256 || !s.equals("OK")&&!findings.isEmpty())throw new IOException();
        var out=status(s).put("revision",REVISION);var safe=out.putArray("findings");
        for(var f:findings){
            var code=f.path("code").asText();var level=f.path("level").asText();var pos=f.path("upstreamPosition");
            if(!code.matches("[A-Z]{3}\\.[0-9]{3}") || !level.matches("L[0-8]") ||
                    !pos.isIntegralNumber() || !pos.canConvertToInt() || pos.intValue()<0)throw new IOException();
            safe.addObject().put("code",code).put("level",level).put("upstreamPosition",pos.intValue());
        }
        return out;
    }
    private static ObjectNode decodeRewrite(byte[] data)throws IOException{
        var n=JSON.readTree(data);
        if(n==null || !REVISION.equals(n.path("revision").textValue()))throw new IOException();
        var s=n.path("status").asText();
        if(!Set.of("ENGINE_ERROR","INVALID_INPUT","PARSE_REJECTED","EXPECTED_SINGLE_STATEMENT","NEEDS_SCHEMA",
            "UPSTREAM_NOOP","NEEDS_ORDERED_BATCH","UNCHANGED","OUTPUT_LIMIT","UNKNOWN_RULE","UNVERIFIED_PREVIEW").contains(s))throw new IOException();
        var out=status(s).put("revision",REVISION);
        if(s.equals("UNVERIFIED_PREVIEW")){
            if(!n.path("candidate").isTextual() || n.path("candidate").asText().isBlank())throw new IOException();
            out.put("candidate",n.path("candidate").asText());
        }
        return out;
    }
    static ObjectNode audit(Path exe,String sql,long batchEnd){
        return invoke(exe,sql,batchEnd,null);
    }
    static ObjectNode invoke(Path exe,String sql,long batchEnd,String rewrite){
        if(sql==null)return status("NO_SAMPLE");
        if(sql.codePointCount(0,sql.length())>=10000)return status("POSSIBLY_TRUNCATED");
        long end=Math.min(batchEnd,System.nanoTime()+TimeUnit.SECONDS.toNanos(3));
        if(end<=System.nanoTime())return status("TIMEOUT");
        Process p=null;
        try{
            var builder=new ProcessBuilder(exe.toString()).redirectError(ProcessBuilder.Redirect.DISCARD);
            if(rewrite!=null)builder.command(exe.toString(),"rewrite",rewrite);
            builder.environment().clear();p=builder.start();final Process child=p;
            var io=new FutureTask<byte[]>(()->{
                try(var stdin=child.getOutputStream()){stdin.write(sql.getBytes(StandardCharsets.UTF_8));}
                try(var stdout=child.getInputStream()){return stdout.readNBytes(LIMIT+1);}
            });
            Thread.startVirtualThread(io);
            var data=io.get(end-System.nanoTime(),TimeUnit.NANOSECONDS);
            if(data.length>LIMIT)return status("INVALID_RESPONSE");
            if(!p.waitFor(end-System.nanoTime(),TimeUnit.NANOSECONDS))return status("TIMEOUT");
            if(p.exitValue()!=0)return status("PROCESS_FAILED");
            try{return rewrite==null?decode(data):decodeRewrite(data);}catch(IOException invalid){return status("INVALID_RESPONSE");}
        }catch(TimeoutException e){return status("TIMEOUT");}
        catch(InterruptedException e){Thread.currentThread().interrupt();return status("INTERRUPTED");}
        catch(IOException|ExecutionException e){return status("PROCESS_FAILED");}
        finally{if(p!=null && p.isAlive())p.destroyForcibly();}
    }
}
