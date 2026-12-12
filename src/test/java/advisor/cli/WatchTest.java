package advisor.cli;

import java.nio.file.*;
import java.io.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WatchTest {
    @TempDir Path dir;
    @Test void onceAndRestartDeduplicateSupportSilenceAndAcknowledgeWithoutJdbc()throws Exception{
        var previous=new TrendTest();previous.dir=dir;
        var old=previous.window(1,"1",20).report(false);
        var recent=previous.window(2,"2",20).report(false);
        Path a=Files.writeString(dir.resolve("old"),old.toString());
        Path b=Files.writeString(dir.resolve("new"),recent.toString());
        Path state=dir.resolve("state");
        String[] args={"watch","--baseline",a.toString(),"--current",b.toString(),"--state",state.toString(),"--once"};
        var muted=go(args,"--mute-until","2099-01-01T00:00:00Z");
        assertEquals(1,muted.path("muted").asInt());
        var sent=go(args);
        assertEquals(1,sent.path("alerts").size());
        assertEquals(0,go(args).path("alerts").size());
        String key=sent.at("/alerts/0/checksum").asText();
        assertEquals(1,go(args,"--ack",key).path("acknowledged").asInt());
        Files.writeString(b,previous.window(3,"0.1",20).report(false).toString());
        assertEquals(1,go(args).path("recovered").asInt());
        assertEquals(old.toString(),Files.readString(a));
    }
    private com.fasterxml.jackson.databind.JsonNode go(String[] base,String...opts)throws Exception{
        var args=new java.util.ArrayList<>(java.util.List.of(base));args.addAll(java.util.List.of(opts));
        var out=new StringWriter();var err=new StringWriter();
        int rc=Main.run(args.toArray(String[]::new),new StringReader(""),new PrintWriter(out,true),new PrintWriter(err,true),
                (u,n,p)->{throw new AssertionError("offline");});
        assertEquals(0,rc,err::toString);return SlowLogCommand.JSON.readTree(out.toString());
    }
}
