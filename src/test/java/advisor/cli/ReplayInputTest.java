package advisor.cli;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.cli.WorkloadOnline.JSON;

class ReplayInputTest {
    @TempDir Path dir;
    static final String first=BusinessShapeCliTest.SQL+" ;", second=first.replace("02-29","02-28");
    static String file(String sql){return "{\"version\":1,\"templates\":{\"AB\":{\"sql\":\""+sql+"\"}}}";}
    Main.Connector connector=(u,n,p)->{throw new AssertionError("unexpected connection");};
    String schema="source",firstProof=first,secondProof=second;
    String output;
    JsonNode run(int expected,String replay,String... flags)throws Exception{
        var d=JSON.createObjectNode();
        var c=d.putArray("classes").addObject().put("attribute","fingerprint").put("checksum","AB")
                .put("query_count",1).put("fingerprint","select ?");
        c.putObject("metrics").putObject("Query_time").put("sum","1");
        c.putObject("example").put("query",first);
        var profile=JSON.createObjectNode().put("url","jdbc:mysql://localhost/clone").put("user","reader").put("sourceSchema","source");
        var proof=profile.putObject("samples").putObject("AB").put("schema",schema).put("sha256",WorkloadTarget.sha(firstProof));
        if(secondProof!=null)proof.put("secondSha256",WorkloadTarget.sha(secondProof));
        var input=dir.resolve("digest");var target=dir.resolve("target");var path=dir.resolve("private_sentinel");
        JSON.writeValue(input.toFile(),d);JSON.writeValue(target.toFile(),profile);Files.writeString(path,replay);
        var args=new ArrayList<>(List.of("workload","--digest",input.toString(),"--target-profile",target.toString(),
                "--mode","compare","--password-stdin","--isolated-readonly","--replay-file",path.toString()));
        args.addAll(List.of(flags));
        var out=new StringWriter();
        int rc=Main.run(args.toArray(String[]::new),new StringReader("x\n"),new PrintWriter(out,true),new PrintWriter(out,true),connector);
        output=out.toString();
        assertFalse(output.contains("private_sentinel")||output.contains("2024-02")||output.contains("reader"),output);
        assertEquals(expected,rc,output);
        return expected==2||!args.contains("json")?null:JSON.readTree(output);
    }
    JsonNode run(int expected,String replay)throws Exception{
        return run(expected,replay,"--auto-optimize","--auto-shape","join3","--format","json");
    }
    @Test void rejectEntireFileBeforeOpening()throws Exception{
        String s=file(second);
        for(var bad:List.of(s+s,s.replace("1,","2,"),s.replace("1,","1,\"version\":1,"),s.replace("1,","1.0,"),
                s.replace("AB","CD"),s.replace("\"sql\"","\"url\":\"private_sentinel\",\"sql\""),
                s.replace("1,","1,\"target\":{},"),s+" ".repeat(1048577),s.replace("\"AB\"", "\"CD\":{},\"AB\"")))
            run(2,bad);
        run(2,s,"--auto-optimize");run(2,s,"--auto-shape","join3");
        run(2,s,"--auto-optimize","--auto-shape","exists");
    }
    @Test void sixKnownKeysAreRejectedEvenOutsideTopN()throws Exception{
        var path=dir.resolve("six");
        var document=JSON.createObjectNode().put("version",1);
        var templates=document.putObject("templates");
        var ids=Set.of("A","B","C","D","E","F");
        ids.forEach(id->templates.putObject(id).put("sql",second));
        JSON.writeValue(path.toFile(),document);
        assertThrows(IOException.class,()->ReplayInput.read(path,ids));
        templates.remove("A");
        JSON.writeValue(path.toFile(),document);
        var input=ReplayInput.read(path,ids);
        var t=new advisor.workload.PtDigestReader.Template("F","select ?",1,java.math.BigDecimal.ONE,first,null,null);
        var row=new advisor.workload.WorkloadRanking.Row(6,t,null,null);
        assertEquals("REPLAY_LIMIT",input.admit(row,null,null,null).rejection());
    }
    @Test void noFallbackToOriginal()throws Exception{
        assertEquals("REPLAY_MISSING",run(0,"{\"version\":1,\"templates\":{}}").at("/items/0/replay/reasonCode").asText());
        for(String other:List.of(first+" ",second.replace("orders","Orders"),second.replace("'2024-02-28'","?"))){
            secondProof=other;run(0,file(other));
        }
        for(String proof:new String[]{null,second+" "}){
            secondProof=proof;assertEquals("SAMPLE_NOT_CONFIRMED",run(0,file(second)).at("/items/0/replay/reasonCode").asText());
        }
        secondProof=second;firstProof=first+" ";run(0,file(second));
        firstProof=first;schema="other";run(0,file(second));
    }
}
