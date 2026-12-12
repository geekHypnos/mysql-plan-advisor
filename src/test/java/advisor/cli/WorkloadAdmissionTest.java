package advisor.cli;

import java.util.*;
import org.junit.jupiter.api.Test;
import advisor.workload.PtDigestReader.Template;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadAdmissionTest {
    Template t(String s){return new Template("AB","fp",1,BigDecimal.ONE,s,null,null);}
    WorkloadTarget target(String s,String schema){return new WorkloadTarget("jdbc:mysql://localhost:3306/clone","reader","source",
        Map.of("AB",new WorkloadTarget.Attestation(schema,WorkloadTarget.sha(s))));}
    @Test void pinnedRecursiveShapesAreAdmittedWithoutTurningDictionaryRoutesIntoExplain()throws Exception{
        var seen=new TreeSet<Integer>();
        for(String line:java.nio.file.Files.readAllLines(java.nio.file.Path.of("benchmarks/business-sql/parity/direct/index-common-cases.jsonl"))){
            var n=new com.fasterxml.jackson.databind.ObjectMapper().readTree(line);
            if(!"RECURSIVE_ADVISOR_REQUIRES_ENV".equals(n.path("status").asText()))continue;
            int id=n.required("ordinal").intValue();String sql=n.required("sql").asText();
            var source=new WorkloadTarget.Attestation("sakila",WorkloadTarget.sha(sql),id==48?WorkloadTarget.DoubleQuotes.STRING_LITERAL:null);
            var target=new WorkloadTarget("jdbc:mysql://localhost/sakila","reader","sakila",Map.of("AB",source));
            var admitted=target.admit(t(sql),true,true,WorkloadSettings.DEFAULT,null,true);
            assertNull(admitted.rejection(),()->"fixture "+id);
            if(id==47||id==48){assertNull(admitted.prepared());assertTrue(admitted.queryIndexOnly());assertTrue(admitted.indexes().catalogOnly());}
            else assertNotNull(admitted.prepared());
            assertTrue(seen.add(id));
        }
        assertEquals(Set.of(47,48,66,67,69,73),seen);
    }

    @Test void rejectBeforeJdbc(){
        var sql=GroupedYearComparisonTest.SQL;
        assertNull(target(sql,"source").reject(t(sql)));
        assertEquals("UNBOUND_PARAMETER",target("SELECT id FROM t WHERE id=?","source").reject(t("SELECT id FROM t WHERE id=?")).code());
        assertEquals("SCHEMA_AMBIGUOUS",target(sql,"other").reject(t(sql)).code());
        assertEquals("SAMPLE_NOT_CONFIRMED",target(sql+" WHERE flag=1","source").reject(t(sql)).code());
        assertEquals("NO_SAMPLE",target(sql,"source").reject(t(null)).code());
        for(var unsafe:List.of("UPDATE t SET flag=1","SELECT id FROM t; SELECT id FROM t","SELECT * FROM other.t")){
            assertNotNull(target(unsafe,"source").reject(t(unsafe)),unsafe);
        }
    }
    @Test void dictionaryOnlyNeedsExplicitRuleAttestationAndAnEntireLocalReadShape(){
        var settings=WorkloadSettings.DEFAULT;var rules=new WorkloadRewrites(List.of("having"),List.of());
        String q="SELECT state,COUNT(*) FROM d GROUP BY state HAVING state IN ('GA','TX') ORDER BY state";
        var target=target(q,"source");
        assertTrue(target.admit(t(q),true,false,settings,rules).rewriteMetadataOnly());
        assertNotNull(target.admit(t(q),false,false,settings,rules).rejection());
        assertNotNull(target.admit(t(q),true,false,settings).rejection());
        assertNotNull(target(q,"other").admit(t(q),true,false,settings,rules).rejection());
        assertNotNull(target(q+" ","source").admit(t(q),true,false,settings,rules).rejection());
        for(var unsafe:List.of(q.replace("FROM d","FROM other.d"),q.replace("'GA'","?"),q+" FOR UPDATE",
                q+"; SELECT 1",q.replace("COUNT(*)","unapproved_fn(state)"),q.replace("FROM d","FROM (SELECT state FROM d) d"))){
            assertNotNull(target(unsafe,"source").admit(t(unsafe),true,false,settings,rules).rejection(),unsafe);
        }
        var count=new WorkloadRewrites(List.of("countstar"),List.of());
        for(String[] sample:List.of(new String[]{"SELECT count(col) FROM tbl GROUP BY 1;","AGGREGATE_GROUP_ORDINAL"},
                new String[]{"SELECT COUNT(tb.col) FROM tbl GROUP BY 1;","UNRESOLVED_COUNT_QUALIFIER"})){
            assertEquals(sample[1],target(sample[0],"source").admit(t(sample[0]),true,false,settings,count).rejection().code());
        }
        String valid="SELECT count(t.id) AS n FROM tbl AS t";
        assertTrue(target(valid,"source").admit(t(valid),true,false,settings,count).rewriteMetadataOnly());
        var distinct=new WorkloadRewrites(List.of("distinctstar"),List.of());
        assertTrue(target("SELECT DISTINCT d.* FROM d","source").admit(t("SELECT DISTINCT d.* FROM d"),true,false,settings,distinct).rewriteMetadataOnly());
    }
    @Test void wildcardMetadataMustCoverEverySourceBeforeOpeningConnection(){
        var rules=new WorkloadRewrites(List.of("star2columns"),List.of());
        String q="SELECT DISTINCT x.* FROM t x JOIN u y ON x.id=y.id UNION ALL SELECT z.* FROM t z";
        assertTrue(target(q,"source").admit(t(q),true,false,WorkloadSettings.DEFAULT,rules).rewriteMetadataOnly());
        for(String bad:List.of(q.replace("JOIN u","JOIN other.u"),q.replace("FROM t z","FROM other.t z"),
                q.replace("z.*","bad.*"),q+" FOR UPDATE",q.replace("x.id=y.id","x.id=?"))){
            assertNotNull(target(bad,"source").admit(t(bad),true,false,WorkloadSettings.DEFAULT,rules).rejection(),bad);
        }
    }
    @Test void rejectUrlOptionsAndInactiveSchemaBeforeConnecting(){
        for(String url:List.of("jdbc:mysql://host/clone?options=x","jdbc:mysql://host/","jdbc:mysql://h1,h2/clone"))
            assertThrows(IllegalArgumentException.class,()->new WorkloadTarget(url,"reader","source",Map.of()));
    }
    @Test void metadataCountRequiresAllBranchesAndNeverEnablesCompare(){
        var count=new WorkloadRewrites(List.of("countstar"),List.of());
        String sql="SELECT COUNT(l.id) AS n FROM t l LEFT JOIN u r ON l.id=r.id UNION ALL SELECT id FROM v";
        var settings=WorkloadSettings.DEFAULT;
        assertTrue(target(sql,"source").admit(t(sql),true,false,settings,count).rewriteMetadataOnly());
        assertNotNull(target(sql,"source").admit(t(sql),false,false,settings,count).rejection());
        for(String bad:List.of(sql.replace("JOIN u","JOIN other.u"),sql.replace("FROM v","FROM other.v"),
                sql.replace("l.id)","id)"),sql.replace("l.id)","missing.id)"),sql.replace("l.id)","r.id)"),
                sql+" WHERE id=?",sql+" FOR UPDATE",sql+"; DELETE FROM t",sql+" WHERE id IN (SELECT id FROM w)")){
            assertNotNull(target(bad,"source").admit(t(bad),true,false,settings,count).rejection(),bad);
        }
    }
}
