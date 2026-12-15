package advisor.core;

import advisor.internal.IndexEvidence;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IndexCoverageEvidenceTest {
    private static MetadataReader.KeyPart part(String name,String dir){return new MetadataReader.KeyPart(name,null,dir);}
    private List<IndexEvidence> review(String sql,String table,MetadataReader.KeyPart... parts){
        var cols=Map.of("id","int","a","int","b","int","c","int");
        var idx=new HashMap<String,List<List<MetadataReader.KeyPart>>>();
        for(String t:List.of("t","u","v"))idx.put(t,List.of());
        if(parts.length>0)idx.put(table,List.of(List.of(parts)));
        var meta=new MetadataReader(Map.of("t",cols,"u",cols,"v",cols),idx,List.of(),Map.of(),Map.of(),
                Map.of(),Map.of(),Map.of("t","CREATE TABLE t","u","CREATE TABLE u","v","CREATE TABLE v"),Map.of());
        var options=AnalyzeOptions.DEFAULT.withFixedSortPolicy();
        var advisor=IndexAdvisor.prepare(ColumnResolver.resolve(SelectGuard.parseForIndexHints(sql),meta.columns()),meta,options);
        var evidence=new ArrayList<IndexEvidence>();
        assertEquals(advisor.candidates(options,Map.of(),0),advisor.candidates(options,Map.of(),0,evidence));
        return evidence.stream().filter(e->e.table().equals(table)).toList();
    }
    @Test void samePhysicalKeyDifferentNeeds(){
        String sql="select id from t where a=1 order by b,c";
        var a=part("a","A");var b=part("b","D");var c=part("c","D");
        var covered=review(sql,"t",a,b,c).getFirst();
        assertEquals("EXISTING_PREFIX_COVERS",covered.status());
        assertTrue(covered.uses().containsAll(Set.of("EQUALITY","ORDER")));
        assertEquals("NEEDS_TEST",review(sql,"t",a,b,part("c","A")).getFirst().status());
        assertEquals("EXISTING_PREFIX_COVERS",review("select id from t where a=1 and b=2 and c=3","t",a,b,part("c","A")).getFirst().status());
        assertEquals("NEEDS_TEST",review(sql,"t",part("b","A"),a,c).getFirst().status());
        assertEquals("COVERAGE_UNPROVEN",review(sql,"t",a,part("b",null),c).getFirst().status());
        assertEquals("COVERAGE_UNPROVEN",review(sql,"t",new MetadataReader.KeyPart("a",2,"A"),b,c).getFirst().status());
        assertTrue(review("select id from t where missing=1","t",a).isEmpty());
    }
    @Test void distinguishStructuralChangeFromCounters(){
        String sql="SELECT id FROM t WHERE id=1";
        var handle=new MysqlAdvisor().prepareAnalysis(sql,AnalyzeOptions.DEFAULT);
        var f=new advisor.mysql.BorrowedConnectionTest.Fake();
        f.expectedSql=sql;
        var signatures=new ArrayList<String>();
        for(String suffix:List.of(" AUTO_INCREMENT=1"," AUTO_INCREMENT=22"," AUTO_INCREMENT=33 ROW_FORMAT=DYNAMIC","")){
            f.tableDefinition="CREATE TABLE t (id INT AUTO_INCREMENT) ENGINE=InnoDB"+suffix;
            var facts=new ArrayList<IndexEvidence>();
            assertDoesNotThrow(()->handle.inspect(f.connection(),facts));
            signatures.add(facts.getFirst().definition());
        }
        assertEquals(signatures.getFirst(),signatures.get(1));
        assertEquals(signatures.getFirst(),signatures.get(3));
        assertNotEquals(signatures.getFirst(),signatures.get(2));
        assertFalse(signatures.getFirst().contains("CREATE"));
    }
    @Test void defaultPolicyRecognizesJoinAndIgnoresDisplayViews(){
        var cols=Map.of("id","int","a","int");
        var meta=new MetadataReader(Map.of("t",cols,"u",cols),Map.of("t",List.of(),"u",List.of()),List.of());
        var facts=ColumnResolver.resolve(SelectGuard.parseForIndexHints("select t.id from t left join u on t.a=u.a"),meta.columns());
        for(var options:List.of(AnalyzeOptions.DEFAULT,AnalyzeOptions.DEFAULT.withFixedSortPolicy())){
            var evidence=new ArrayList<IndexEvidence>();
            var advisor=IndexAdvisor.prepare(facts,meta,options,true);
            var physical=advisor.candidates(options,Map.of(),0,evidence);
            advisor.fixedReferences(options,physical);
            assertEquals(1,evidence.size());
            assertEquals("u",evidence.getFirst().table());
            assertTrue(evidence.getFirst().uses().contains("JOIN"));
        }
    }
    @Test void derivedLookupKeepsRealOwner(){
        String sql="select l.id from (select a as k from t where b=1 order by c limit 5) d join u l on d.k=l.a join v on v.id=l.id";
        var e=review(sql,"u",part("a","A")).stream().filter(k->k.columns().equals(List.of("a"))).findFirst().orElseThrow();
        assertEquals("EXISTING_PREFIX_COVERS",e.status());
        assertEquals("l",e.source().alias());
        assertTrue(e.uses().contains("JOIN"));
    }
}
