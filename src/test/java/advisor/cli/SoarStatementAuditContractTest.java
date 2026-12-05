package advisor.cli;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Two CLI reports, no connector. A classification, unlocated code or wrong-stage notice cannot pass. */
class SoarStatementAuditContractTest {
    @TempDir Path dir;
    static final ObjectMapper M=new ObjectMapper();
    JsonNode report(JsonNode cases,boolean control) throws Exception{
        if(cases.size()>100){
            var combined=M.createArrayNode();
            for(int i=0;i<cases.size();i+=100){
                var page=M.createArrayNode();
                for(int j=i;j<Math.min(i+100,cases.size());j++)page.add(cases.get(j));
                for(var item:report(page,control))combined.add(item);
            }
            return combined;
        }
        var root=M.createObjectNode();var rows=root.putArray("classes");
        for(int i=0;i<cases.size();i++){
            var c=cases.get(i);var row=rows.addObject();
            row.put("checksum","%032X".formatted(i+1)).put("attribute","fingerprint")
                .put("fingerprint",c.get(control?"controlFingerprint":"fingerprint").asText()).put("query_count",1);
            row.putObject("metrics").putObject("Query_time").put("sum",1);
            row.putObject("example").put("query",c.get(control?"control":"sql").asText());
        }
        var file=dir.resolve("digest.json");M.writeValue(file.toFile(),root);
        var out=new StringWriter();var err=new StringWriter();
        int exit=Main.run(new String[]{"workload","--digest",file.toString(),"--top","100","--format","json",
            "--max-fingerprint-bytes",control?"2048":"1"},new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),
            (u,n,p)->{throw new AssertionError("Unexpected JDBC");});
        assertEquals(0,exit,err::toString);return M.readTree(out.toString()).get("items");
    }
    @Test void everyFrozenProbeHasLocatedPositiveAndNegative() throws Exception{
        JsonNode cases;
        try(var f=getClass().getResourceAsStream("/workload/statement-contract.json")){cases=M.readTree(f);}
        assertEquals(103,cases.size(),"Reconcile both upstream inventories before changing the baseline");
        var pos=report(cases,false);var neg=report(cases,true);assertEquals(cases.size(),pos.size());assertEquals(cases.size(),neg.size());
        var names=new HashSet<String>();
        for(int i=0;i<cases.size();i++){
            var c=cases.get(i);String name=c.get("id").asText(),code=c.get("code").asText(),source=c.get("source").asText();
            assertTrue(names.add(name));boolean located=false;
            for(var f:pos.get(i).get("findings"))if(f.path("code").asText().equals(code))
                for(var l:f.path("locations"))if(source.equals(l.path("source").asText())){
                    if(source.equals("fingerprint"))located|=l.path("metric").asText().equals("fingerprintBytes")
                            && l.path("value").asInt(-1)==c.get("fingerprint").asText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                            && l.path("unit").asText().equals("bytes");
                    else {var span=l.path("span");int a=span.path("start").asInt(-1),b=span.path("end").asInt(-1);
                        located|=a>=0&&a<b&&b<=c.get("sql").asText().length();}
                }
            assertTrue(located,name+": "+code+" absent or not located");
            for(var f:neg.get(i).get("findings"))assertNotEquals(code,f.path("code").asText(),name+" negative");
        }
    }
}
