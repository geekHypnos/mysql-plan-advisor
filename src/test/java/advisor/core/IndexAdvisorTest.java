package advisor.core;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IndexAdvisorTest {
    @Test void namesDeriveFromOrderedPartsNotPrefixLengthsAndRemainDetached(){
        var c=new IndexCandidate("db.t",List.of("a","label"),"","",Map.of("label",10));
        assertEquals("idx_a_label",c.suggestedName());
        assertEquals("ix_a_label",c.suggestedName("ix_"));
        assertEquals("a_label",c.suggestedName(""));
        String longCol="a".repeat(59);
        assertEquals("idx_"+longCol,new IndexCandidate("t",List.of(longCol,"b"),"","").suggestedName());
        var h=new MysqlAdvisor().inspectIndexHints("select * from db.t where a=1").getFirst();
        assertEquals("SCHEMA_UNVERIFIED",h.status());
        assertEquals("ALTER TABLE `db`.`t` ADD INDEX `ix_a` (`a`)",h.previewWithPrefix("ix_"));
        for(String bad:List.of("ix.","a b","a".repeat(65)))assertThrows(IllegalArgumentException.class,()->c.suggestedName(bad));
        assertThrows(IllegalArgumentException.class,()->new IndexCandidate("t",List.of("PRIMARY"),"","").suggestedName(""));
    }
    @Test void detachedPreviewPreservesQualifiedTargetPartOrderAndPrefixUnits(){
        var candidate=new IndexCandidate("db.order",List.of("tenant","label"),"","",Map.of("label",191));
        assertEquals("ALTER TABLE `db`.`order` ADD INDEX `idx_lookup` (`tenant`, `label`(191))",
                candidate.previewAddIndex("idx_lookup"));
        var ordinary=candidates("SELECT * FROM t WHERE a=1 AND c>3",List.of()).getFirst();
        assertEquals("ALTER TABLE `t` ADD INDEX `select` (`a`, `c`)",ordinary.previewAddIndex("select"));
        for(String name:List.of("","PRIMARY","db.idx","idx x","x`", "z".repeat(65)))
            assertThrows(IllegalArgumentException.class,()->candidate.previewAddIndex(name));
    }
    @Test void detachedPreviewDoesNotRepairMalformedCallerBuiltCandidates(){
        for(var bad:List.of(new IndexCandidate("db.t.",List.of("a"),"",""),
                new IndexCandidate("t",List.of("a","A"),"",""),
                new IndexCandidate("t",List.of("a"),"","",Map.of("b",3)),
                new IndexCandidate("t",List.of("a"),"","",Map.of("a",0))))
            assertThrows(IllegalArgumentException.class,()->bad.previewAddIndex("idx"));
    }
    static List<IndexCandidate> candidates(String sql,List<List<String>> keys){
        var types=Map.of("id","int","a","int","b","date","c","bigint","d","int","body","text");
        var meta=new MetadataReader(Map.of("t",types,"u",types),Map.of("t",keys,"u",List.of()),List.of());
        return IndexAdvisor.suggest(ColumnResolver.resolve(SelectGuard.parse(sql),meta.columns()),meta);
    }
    @Test void orderedPrefixAndColumnDedup(){
        String sql="select * from t where a=1 and a=2 and b>3 order by c";
        assertTrue(candidates(sql,List.of(List.of("a","b","c","d"))).isEmpty());
        assertEquals(List.of("a","b","c"),candidates(sql,List.of(List.of("b","a","c"))).getFirst().columns());
    }
    @Test void projectionAliasDoesNotExtendIndex(){
        assertEquals(List.of("a"),candidates("select year(b) as id from t where a=1 order by id",List.of()).getFirst().columns());
    }
    @Test void mergedColumnDoesNotSuppressIndependentPredicate(){
        var natural=candidates("select * from t natural join u where id=1 and t.a=2",List.of());
        assertEquals(1,natural.size());assertEquals(List.of("a"),natural.getFirst().columns());
        var using=candidates("select * from t join u using(id) where id=1 and t.a=2",List.of());
        assertEquals(List.of(List.of("id","a"),List.of("id")),using.stream().map(IndexCandidate::columns).toList());
        for(var join:List.of("using(id)","on t.id=u.id")){
            var eligible=candidates("select * from t left join u "+join,List.of());
            assertEquals(List.of("u"),eligible.stream().map(IndexCandidate::table).toList());
        }
        assertTrue(candidates("select * from t join u using(missing)",List.of()).isEmpty());
    }
    @Test void selfJoinAliasesNeverCombined(){
        var cs=candidates("select * from t x join t y on x.a=y.b where y.c=1",List.of());
        assertEquals(Set.of(List.of("a"),List.of("b","c")),new HashSet<>(cs.stream().map(IndexCandidate::columns).toList()));
    }
    @Test void unsupportedTypesAndDisjunction(){
        assertTrue(candidates("select * from t where body='x'",List.of()).isEmpty());
        assertTrue(candidates("select * from t where a=1 or b=2",List.of()).isEmpty());
    }
    @Test void groupWinsOverUnrelatedOrder(){
        assertEquals(List.of("a","b"),candidates("select b from t where a=1 group by b order by c",List.of()).getFirst().columns());
    }
    @Test void keepsFiltersButDoesNotAssembleFragmentsOfUnusableSorts(){
        for(String tail:List.of("order by b asc,c desc","order by b,year(b)","order by b,missing",
                "and (id=1 or d=2) order by b","and year(b)=2024 order by c",
                "and body='x' order by c")){
            var cs=candidates("select * from t where a=1 "+tail,List.of());
            assertEquals(List.of("a"),cs.getFirst().columns(),tail);
        }
        assertEquals(List.of("a","b","c"),candidates("select * from t where a=1 order by b desc,c desc",List.of()).getFirst().columns());
        assertEquals(List.of("a"),candidates("select * from t,u where t.a=1 order by t.b,u.c",List.of()).getFirst().columns());
        assertEquals(List.of("a"),candidates("select b as k from t where a=1 group by b,k",List.of()).getFirst().columns());
        assertEquals(List.of("a"),candidates("select b as k from t where a=1 order by b,k",List.of()).getFirst().columns());
    }
    @Test void unindexableExistsBlocksOnlyTheOuterSuffix(){
        var cs=candidates("select * from t where t.a=2 and exists(select id from u where u.a=1 order by u.b) order by t.c",List.of());
        assertEquals(List.of(List.of("a"),List.of("a","b")),cs.stream().map(IndexCandidate::columns).toList());
    }
    @Test void limitsApplyToColumnsAndWholeReport(){
        var cs=candidates("select * from t w,t x,t y,t z where w.id=1 and x.a=2 and y.b=3 and z.c=4 and z.b=1 and z.a=1 and z.id=1",List.of());
        assertEquals(3,cs.size());assertTrue(cs.stream().allMatch(c->c.columns().size()<=3));
    }
}
