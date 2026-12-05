package advisor.workload;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PtDigestReaderTest {
    static PtDigestReader.Digest fixture(String type) throws Exception {
        try(var in=PtDigestReaderTest.class.getResourceAsStream("/workload/"+type+".fixture.json")){
            return PtDigestReader.read(in);
        }
    }
    static PtDigestReader.Digest read(String json) throws IOException {
        return PtDigestReader.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }
    static String row(String id,String sum){
        return "{\"attribute\":\"fingerprint\",\"checksum\":\""+id+"\",\"fingerprint\":\"select ?\",\"query_count\":2,\"metrics\":{\"Query_time\":{\"sum\":"+sum+"}}}";
    }
    static String report(String... rows){return "{\"classes\":["+String.join(",",rows)+"]}";}
    @Test void readsRealOutputWithoutConfusingExampleTimeWithClassTime() throws Exception {
        var d=fixture("json"); var a=d.classes().getFirst();
        assertEquals(2,d.classes().size());assertEquals(2,a.calls());
        assertEquals(new BigDecimal("18.000003"),d.globalSeconds());
        assertEquals(new BigDecimal("10.000003"),a.seconds());
        assertEquals("UPDATE tasks SET flag=1",a.sample());assertEquals("2025-01-01T01:00:06",a.lastSeen());
        assertTrue(fixture("json-anon").classes().stream().allMatch(c->c.sample()==null));
    }
    @Test void optionalWindowCannotEchoArbitraryText() throws Exception {
        String base=row("AB","1");
        String prefix=base.substring(0,base.length()-1)+",\"ts_min\":\"";
        assertEquals("2025-01-02T03:04:05Z",read(report(prefix+"2025-01-02T03:04:05Z\"}")).classes().getFirst().firstSeen());
        for(String bad:new String[]{"not-for-public-report","2025-02-30T00:00:00","2025-01-01T00:00:00+00:00[Europe/Paris]"}){
            var ex=assertThrows(IOException.class,()->read(report(prefix+bad+"\"}")));
            assertTrue(ex.getMessage().contains("classes[0].ts_min"));assertFalse(ex.getMessage().contains(bad));
        }
    }
    @Test void emptyUnknownFieldsAndDifferentKeysWithSameDisplayFingerprint() throws Exception {
        assertTrue(read("{\"extra\":true,\"classes\":[]}").classes().isEmpty());
        assertEquals(2,read(report(row("AB","2.90000000000000012"),row("CD","0"))).classes().size());
        assertEquals(new BigDecimal("2.90000000000000012"),read(report(row("AB","2.90000000000000012"))).classes().getFirst().seconds());
    }
    @Test void rejectUnrankableClassesAndMalformedOrMultipleDocuments(){
        String a=row("AB","1");
        for(String bad:new String[]{report(a.replace("fingerprint\",\"checksum","user\",\"checksum")),report(a,a),
                report(row("AB","-1")),report(a.replace("\"query_count\":2","\"query_count\":1.1")),
                report(row("AB","1e9999999")),report(a.replace("sum","avg")),report(a)+" {}",report(a).substring(2),
                "{\"classes\":[],\"classes\":[]}",report(a.replace("select ?","x".repeat(70000)))})
            assertThrows(IOException.class,()->read(bad));
    }
}
