package advisor.mysql;

import advisor.core.MysqlAdvisor;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import static advisor.mysql.MetadataRewriteParityIT.*;
import static org.junit.jupiter.api.Assertions.*;

/** Compare the pinned Go output separately from the normal, metadata-backed workload. */
final class MembershipReferenceEffects {
    static void verify(Path jar,Path dir,String version,String url,Connection reader,MysqlAdvisor sdk)throws Exception{
        var m=VerifyReleaseIT.JSON;
        var refs=new ArrayList<JsonNode>();
        var source=Path.of("benchmarks/business-sql/parity/direct");
        var hash=MessageDigest.getInstance("SHA-256");
        for(var pin:List.of(
                Map.entry("subquery-join.jsonl","c86b337c4f7089bf4303793f16af480c6ed58d39efd24d168f8c61412427efea"),
                Map.entry("subquery-contexts.jsonl","a29064201b3eda46553960406386ba2dae5ec14a56342f320f9bdf11df888ae3"))){
            var bytes=Files.readAllBytes(source.resolve(pin.getKey()));
            assertEquals(pin.getValue(),HexFormat.of().formatHex(hash.digest(bytes)));
            for(var line:new String(bytes,StandardCharsets.UTF_8).lines().toList())refs.add(m.readTree(line));
        }
        assertEquals(28,refs.size());
        var run=Files.createTempDirectory(dir,"subquery-");
        var input=m.createObjectNode();var classes=input.putArray("classes");
        var profile=m.createObjectNode().put("url",url).put("user","reader").put("sourceSchema","fixture");
        var samples=profile.putObject("samples");
        for(int i=0;i<refs.size();i++){
            String key=String.format("%04X",i+1),sql=refs.get(i).path("input").asText();
            WorkloadReleaseIT.add(classes,key,"membership "+key,"1",1,sql);
            samples.putObject(key).put("schema","fixture").put("sha256",HexFormat.of().formatHex(hash.digest(sql.getBytes(StandardCharsets.UTF_8))));
        }
        var digest=run.resolve("digest.json");var cfg=run.resolve("profile.json");var priv=run.resolve("private.json");
        m.writeValue(digest.toFile(),input);m.writeValue(cfg.toFile(),profile);
        var build=WorkloadReleaseIT.jarSha256();
        var pub=VerifyReleaseIT.run(jar,run,"public",List.of("workload","--digest",digest.toString(),"--target-profile",cfg.toString(),
                "--top","28","--mode","analyze","--isolated-readonly","--password-stdin","--soar-rewrite","sub2join",
                "--include-sql","--private-report",priv.toString(),"--format","json"),true);
        assertFalse(pub.toString().contains("private_fixture"));
        var items=m.readTree(priv.toFile()).path("items");
        assertEquals(refs.size(),items.size());
        var out=m.createObjectNode().put("mysql",version).put("jarSha256",build);
        var cases=out.putArray("cases");
        for(int i=0;i<refs.size();i++){
            var ref=refs.get(i);var item=items.get(i);
            String sql=ref.path("input").asText();
            assertEquals(String.format("%04X",i+1),item.path("checksum").asText());
            var candidate=sdk.joinMembership(reader,sql).candidateSql();
            assertEquals(candidate,item.at("/_private/candidateSql/0").asText(),()->sql+": "+item.path("verification")+" "+item.path("rewriteSteps"));
            assertFalse(item.has("measurement"));
            var original=rows(reader,sql);
            assertEquals(0,original.err());
            check(original,rows(reader,candidate),sql.contains("ORDER BY"));
            // Only the fixture runs the pinned, potentially invalid reference.
            var fixed=rows(reader,ref.path("fixed").asText());
            var row=cases.addObject().put("line",i+1).put("verification",item.at("/verification/reasonCode").asText())
                    .put("checkedSameLabelsTypesRows",true).put("fixedErrno",fixed.err());
            row.set("original",m.valueToTree(original.data()));
            if(fixed.err()==0){
                assertEquals(original.labels(),fixed.labels());assertEquals(original.types(),fixed.types());
                row.set("fixed",m.valueToTree(fixed.data()));
            }else assertTrue(Set.of(1052,1054).contains(fixed.err()),sql);
            if(i==27){assertEquals(1,original.data().size());assertEquals(6,fixed.data().size());}
        }
        assertEquals(build,WorkloadReleaseIT.jarSha256());
        m.writerWithDefaultPrettyPrinter().writeValue(run.resolve("evidence.json").toFile(),out);
    }
}
