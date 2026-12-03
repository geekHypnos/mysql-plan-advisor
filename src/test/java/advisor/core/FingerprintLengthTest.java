package advisor.core;

import java.util.List;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FingerprintLengthTest {
    private final MysqlAdvisor sdk=new MysqlAdvisor();
    private static List<Finding> lengths(List<Finding> hits){return hits.stream().filter(f->f.code().equals("CLA.012")).toList();}

    @Test void validatedSelectAndMutationUseNormalizedLengthNotRawLength(){
        assertTrue(lengths(sdk.reviewSql("SELECT '"+"p".repeat(4000)+"' FROM t")).isEmpty());
        assertTrue(lengths(sdk.reviewSql("SELECT id FROM t WHERE id IN ("+"100,".repeat(1023)+"101)")).isEmpty());
        String expr=String.join(", ",java.util.Collections.nCopies(180,"t.business_flag"));
        String sql="SELECT "+expr+" FROM t";
        var hit=lengths(sdk.reviewSql(sql)).getFirst();assertEquals(sql.length(),hit.evidence().getFirst().value());
        assertEquals(new Evidence.Span(0,sql.length()),hit.evidence().getFirst().span());
        assertFalse(hit.toString().contains("business_flag"));
        String update="UPDATE t SET "+String.join(", ",java.util.stream.IntStream.range(0,200).mapToObj(i->"flag"+i+" = 999").toList());
        assertEquals(update.replace("999","?").length(),lengths(sdk.reviewMutationSql(update)).getFirst().evidence().getFirst().value());
    }

    @Test void exactInputDoesNotNormalizeAgainAndUsesUtf8Bytes(){
        String fp="select `订单` from t where id in(?+)";int bytes=fp.getBytes(StandardCharsets.UTF_8).length;
        assertTrue(sdk.reviewPerconaFingerprint(fp,bytes).isEmpty());
        var hit=sdk.reviewPerconaFingerprint(fp,bytes-1).getFirst();assertEquals("CLA.012",hit.code());
        var e=hit.evidence().getFirst();assertEquals(bytes,e.value());assertEquals("bytes",e.unit());
        assertEquals("$.perconaFingerprint",e.path());assertFalse(hit.toString().contains("订单"));
        assertThrows(IllegalArgumentException.class,()->sdk.reviewPerconaFingerprint("select ?",-1));
        assertThrows(IllegalArgumentException.class,()->sdk.reviewPerconaFingerprint(null,0));
    }

    @Test void pinnedOracleVectorsForDirectSql()throws Exception{
        try(var in=getClass().getResourceAsStream("/fixtures/fingerprint-length.json")){
            for(JsonNode v:new ObjectMapper().readTree(in)){
                String name=v.get("case").asText(),sql=v.get("sql").asText();
                int bytes=v.get("bytes").asInt();String fp=v.get("fingerprint").asText();
                assertTrue(sdk.reviewPerconaFingerprint(fp,bytes).isEmpty(),name);
                assertEquals(bytes,sdk.reviewPerconaFingerprint(fp,bytes-1).getFirst().evidence().getFirst().value(),name);
                var observed=FingerprintLength.sqlBytes(sql);
                if(java.util.Set.of("comment","executable-comment","null","order","call","whitespace-lines","unary").contains(name)){
                    assertTrue(observed.isEmpty(),name);continue;
                }
                assertEquals(v.get("bytes").asInt(),observed.orElseThrow(()->new AssertionError(name)),name);
            }
        }
    }
    @Test void strictThresholdAndRefusalToGuess(){
        assertTrue(lengths(sdk.reviewSql("SELECT 9876",8)).isEmpty());
        var hit=lengths(sdk.reviewSql("SELECT 9876",7)).getFirst();assertEquals(8,hit.evidence().getFirst().value());
        assertThrows(IllegalArgumentException.class,()->sdk.reviewSql("SELECT 1; SELECT 2",0));
        assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql("UPDATE t SET a=3",-1));
        for(String sql:List.of("SELECT a FROM t WHERE id=(1234)","SELECT x+y FROM t","SELECT a/*c*/b FROM t","SELECT X'AF'","SELECT x IN (2), y FROM t","SELECT x+3 FROM t","SELECT 1e+3","SELECT (null)","SELECT x FROM t WHERE id IN(1)", "SELECT x FROM t ORDER BY x ASC"))
            assertTrue(FingerprintLength.sqlBytes(sql).isEmpty(),sql);
    }
}
