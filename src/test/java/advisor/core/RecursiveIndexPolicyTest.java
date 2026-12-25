package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecursiveIndexPolicyTest {
    private List<String> keys(String sql,boolean fixed){
        var cols=Map.of("id","int","a","int","b","int","c","int");
        var meta=new MetadataReader(Map.of("t",cols,"u",cols,"v",cols),Map.of("t",List.of(),"u",List.of(),"v",List.of()),List.of());
        var options=fixed?AnalyzeOptions.DEFAULT.withFixedSortPolicy():AnalyzeOptions.DEFAULT;
        return IndexAdvisor.suggest(ColumnResolver.resolve(SelectGuard.parseForIndexHints(sql),meta.columns()),meta,options)
                .stream().map(k->k.table()+":"+String.join(",",k.columns())).toList();
    }
    private List<String> references(String sql,boolean fixed){
        var cols=Map.of("id","int","a","int","b","int","c","int");
        var meta=new MetadataReader(Map.of("t",cols,"u",cols),Map.of("t",List.of(),"u",List.of()),List.of());
        var options=fixed?AnalyzeOptions.DEFAULT.withFixedSortPolicy():AnalyzeOptions.DEFAULT;
        var advisor=IndexAdvisor.prepare(ColumnResolver.resolve(SelectGuard.parseForIndexHints(sql),meta.columns()),meta,options);
        var physical=advisor.candidates(options,Map.of(),0);
        var before=advisor.filterColumns();
        var result=advisor.fixedReferences(options,physical);
        assertEquals(before,advisor.filterColumns());
        assertEquals(physical,advisor.candidates(options,Map.of(),0));
        return result==null?List.of():result.keys().stream().map(k->k.table()+":"+String.join(",",k.columns())).toList();
    }
    @Test void comparisonOnlyJoinKeysRequireTwoBoundOperands(){
        String q="select t.id from t left join u on t.a=u.a";
        assertEquals(List.of("t:a"),references(q,true));
        assertEquals(List.of("u:a"),references(q.replace("left","right"),true));
        assertEquals(List.of("t:a,b"),references(q.replace("on t.a=u.a","using(a,b)"),true));
        assertEquals(List.of("t:a,b"),references(q+" and t.b=u.b",true));
        assertEquals(List.of("t:a"),references(q+" and t.b=1",true));
        assertTrue(references(q,false).isEmpty());
        assertTrue(references(q+" where t.a=1",true).isEmpty());
        assertTrue(references(q.replace("left","inner"),true).isEmpty());
        assertTrue(references(q.replace("u.a","u.missing"),true).isEmpty());
        assertTrue(references(q.replace("u.a","t.b"),true).isEmpty());
        assertTrue(references(q.replace("u.a","1"),true).isEmpty());
        assertTrue(references(q.replace("=","<"),true).isEmpty());
    }
    @Test void fixedJoinsAndFiltersAreIndependentAccessPaths(){
        String q="select t.id from t join u on t.a=u.a where t.b=1 and u.c=2";
        assertEquals(List.of("t:a","t:b","u:a","u:c"),keys(q,true));
        assertEquals(List.of("t:a,b","u:a,c"),keys(q,false));
        assertEquals(keys(q,true),keys(q.replace("on t.a=u.a","using(a)"),true));
        assertEquals(List.of("t:b","u:a","u:c"),keys(q.replace("join","left join"),true));
    }
    @Test void repeatedAccessPathsDeduplicateButIndependentJoinsStaySeparate(){
        assertEquals(List.of("t:a","u:a"),keys("select t.id from t join u on t.a=u.a where t.a=1",true));
        assertEquals(List.of("t:a","t:b","u:a","v:b"),keys("select t.id from t join u on t.a=u.a join v on t.b=v.b",true));
        assertEquals(List.of("t:a,b","u:a,b"),keys("select t.id from t join u on t.a=u.a and t.b=u.b",true));
        assertEquals(List.of("t:a","t:b","t:c"),keys("select x.id from t x join t y on x.a=y.b where x.c=1",true));
    }
    @Test void groupedDisplayNeverCombinesPhysicalKeysOrNestedBlocks(){
        String q="select x.id from t x join t y on y.b=x.a where x.c=1";
        assertEquals(List.of("t:b,a","t:c"),references(q,true));
        assertEquals(List.of("t:a","t:b","t:c"),keys(q,true));
        assertTrue(references(q,false).isEmpty());
        String union="select id from t where b=1 union all select id from t where a=2";
        assertEquals(List.of("t:b,a"),references(union,true));
        assertEquals(List.of("t:a","t:b"),keys(union,true));
        assertTrue(references(union.replace("from t where a","from u where a"),true).isEmpty());
        assertTrue(references("select id from t where b=1 and exists(select id from t where a=2)",true).isEmpty());
    }
    @Test void fixedOuterSelfJoinFollowsOperandOrderWithoutChangingLookups(){
        String q="select x.id from t x left join t y on x.a=y.b";
        assertEquals(List.of("t:b"),keys(q,true));
        assertEquals(List.of("t:a,b"),references(q,true));
        assertEquals(List.of("t:a,b"),references(q.replace("left","right"),true));
        assertEquals(List.of("t:b,a"),references(q.replace("x.a=y.b","y.b=x.a"),true));
        assertEquals(List.of("t:a,b","t:c,a"),references(q+" where x.c=1 and y.a=2",true));
        assertEquals(List.of("t:a,b,c"),references(q+" and x.c=y.a",true));
        assertEquals(List.of("t:a,b,c"),references(q.replace("left","inner")+" and x.c=y.a",true));
        assertEquals(List.of("t:a,b","t:c","u:c"),references(q+" join u on u.c=x.c",true));
        assertTrue(references(q,false).isEmpty());
    }
    @Test void existingCompositeCoversDisplayOnlyNotTheLookupSide(){
        var meta=new MetadataReader(Map.of("t",Map.of("id","int","a","int","b","int")),
                Map.of("t",List.of(List.of("a","b"))),List.of());
        var opts=AnalyzeOptions.DEFAULT.withFixedSortPolicy();
        var sql="select x.id from t x left join t y on x.a=y.b";
        var advisor=IndexAdvisor.prepare(ColumnResolver.resolve(SelectGuard.parseForIndexHints(sql),meta.columns()),meta,opts);
        var physical=advisor.candidates(opts,Map.of(),0);
        assertEquals(List.of("b"),physical.getFirst().columns());
        var view=advisor.fixedReferences(opts,physical);
        assertNotNull(view);assertFalse(view.supplemental());assertTrue(view.keys().isEmpty());
        assertEquals(Map.of("t",Set.of("b")),advisor.filterColumns());
    }
    @Test void filteredSelfJoinUsesOnlyEachAliasesOwnPrefix(){
        String q="select x.id from t x join t y on x.a=y.b where x.c=1 and y.a=2";
        assertEquals(List.of("t:a,b","t:c,a"),keys(q,true));
        assertEquals(keys(q,true),keys(q.replace("x.a=y.b","y.b=x.a"),true));
        assertEquals(List.of("t:a","t:b","t:c"),keys(q.replace("y.a=2","y.a>2"),true));
        assertEquals(List.of("t:a","t:b","t:c"),keys(q.replace("join","left join"),true));
        assertEquals(List.of("t:a","t:b","t:c"),keys(q.replace("y.a=2","y.a in (2,3)"),true));
        assertEquals(List.of("t:a","t:b","t:c"),keys(q.replace("x.c=1","x.c in (1,2)"),true));
    }
    @Test void filteredSelfJoinHonorsCoverageLimitsAndSampling(){
        String q="select x.id from t x join t y on x.a=y.b where x.c=1 and y.a=2";
        var meta=new MetadataReader(Map.of("t",Map.of("id","int","a","int","b","int","c","int")),
                Map.of("t",List.of(List.of("c","a","id"))),List.of());
        var opts=AnalyzeOptions.DEFAULT.withFixedSortPolicy();
        var advisor=IndexAdvisor.prepare(ColumnResolver.resolve(SelectGuard.parseForIndexHints(q),meta.columns()),meta,opts);
        var candidates=advisor.candidates(opts,Map.of(),0);
        assertEquals(1,candidates.size());
        assertEquals(List.of("a","b"),candidates.getFirst().columns());
        assertEquals(List.of(new IndexCandidate.Source(0,"y")),candidates.getFirst().sources());
        assertEquals(List.of(List.of("a"),List.of("b")),advisor.candidates(opts.withFixedSortPolicy(1),Map.of(),0)
                .stream().map(IndexCandidate::columns).toList());
        assertEquals(List.of(List.of("a")),advisor.candidates(opts,Map.of("t",Map.of("b",1.0)),10)
                .stream().map(IndexCandidate::columns).toList());
    }
    @Test void membershipDoesNotImplyAnUpstreamJoinKey(){
        String q="select a from t where a in (select id from u where b=2)";
        assertEquals(List.of("u:b"),keys(q,true));assertTrue(keys(q,false).contains("t:a"));
    }
    @Test void simpleDerivedGroupExtendsOnlyItsOwnFilter(){
        String q="select * from (select * from t where a=1 and b=2) d where a=1 and b=2 group by c";
        assertEquals(List.of("t:a,b,c"),keys(q,true));assertEquals(List.of("t:a,b"),keys(q,false));
        assertEquals(List.of("t:a,b"),keys(q.replace("b=2)","b=2 limit 1)"),true));
        assertEquals(List.of("t:a,b"),keys(q.replace("group by c","group by missing"),true));
    }
    @Test void derivedProjectionCanProveTheOppositeLookupButNotAPushdown(){
        String q="select l.id from (select a as k from t where b=1 order by c limit 5) d join u l on d.k=l.a join v on v.id=l.id";
        assertEquals(List.of("t:b,c","u:a","u:id","v:id"),keys(q,true));
        assertFalse(keys(q,false).contains("u:a"));
        for(String invalid:List.of("a as z","a as k,b as k","missing as k"))
            assertFalse(keys(q.replace("a as k",invalid),true).contains("u:a"));
        assertFalse(keys(q.replace("join u","right join u"),true).contains("u:a"));
    }
    @Test void threeTableLookupDoesNotCombineForeignKeysAcrossInstances(){
        var q="select x.id from t x left join u y on x.id=y.a left join v z on y.id=z.b";
        assertEquals(List.of("u:a","v:b"),keys(q,false));
        assertEquals(keys(q,false),keys(q.replace("x.id=y.a","y.a=x.id").replace("y.id=z.b","z.b=y.id"),false));
        for(String suffix:List.of(" where z.c=7"," and z.c>=3"))
            assertTrue(keys(q+suffix,false).stream().noneMatch(k->k.startsWith("t:")||k.contains("a,b")));
        var branch="select x.id from t x where x.a=1 union all select x.id from t x where x.b=2";
        assertEquals(Set.of("t:a","t:b"),new HashSet<>(keys(branch,false)));
    }
    @Test void correlationUsesOnlyTheLocalLookupColumn(){
        String q="select x.id from t x where exists(select y.id from u y where y.a=x.id and y.b=1)";
        for(boolean fixed:List.of(false,true)){
            assertEquals(List.of("u:a,b"),keys(q,fixed));
            assertEquals(keys(q,fixed),keys(q.replace("y.a=x.id","x.id=y.a"),fixed));
            assertEquals(List.of("u:b"),keys(q.replace("x.id and","x.missing and"),fixed));
            assertEquals(List.of("u:b"),keys(q.replace("x.id and","y.id and"),fixed));
            assertEquals(List.of("u:b"),keys(q.replace("y.a=x.id","y.a<x.id"),fixed));
            assertEquals(List.of("u:a,b"),keys(q.replace("from t x","from u x"),fixed));
        }
    }
    @Test void sameInstanceOnDifferentEdgesIsNotOneProvenLookup(){
        String q="select t.id from t join u on t.a=u.a join v on t.b=v.b";
        assertEquals(List.of("t:a","t:b","u:a","v:b"),keys(q,false));
        assertEquals(List.of("t:a,b","u:a,b"),keys("select t.id from t join u on t.a=u.a and t.b=u.b",false));
    }
    @Test void scalarAverageUsesOnlyBoundOuterRange(){
        String q="SELECT id FROM t WHERE a>(SELECT AVG(b) FROM u)";
        assertEquals(List.of("t:a"),keys(q,true));
        assertTrue(keys(q,false).isEmpty());
        assertTrue(keys(q.replace("AVG(b)","AVG(t.b)"),true).isEmpty());
        assertTrue(keys(q.replace("AVG(b)","AVG(missing)"),true).isEmpty());
    }
}
