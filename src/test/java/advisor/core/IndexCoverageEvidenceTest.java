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
    @Test void derivedLookupKeepsRealOwner(){
        String sql="select l.id from (select a as k from t where b=1 order by c limit 5) d join u l on d.k=l.a join v on v.id=l.id";
        var e=review(sql,"u",part("a","A")).stream().filter(k->k.columns().equals(List.of("a"))).findFirst().orElseThrow();
        assertEquals("EXISTING_PREFIX_COVERS",e.status());
        assertEquals("l",e.source().alias());
        assertTrue(e.uses().contains("JOIN"));
    }
}
