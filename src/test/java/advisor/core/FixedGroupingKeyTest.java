package advisor.core;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FixedGroupingKeyTest {
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "select x.d from t x where x.d=1 group by x.d|int|GRP.001|true",
        "select d from t where 2=d and id>0 order by d|bigint|CLA.005|true",
        "select d from t where d=1 or id=2 order by d|int|CLA.005|false",
        "select id as d from t where t.d=1 order by d|int|CLA.005|false",
        "select d from t where d=1 group by d|varchar|GRP.001|false",
        "select d from t where id=1 group by d|int|GRP.001|false",
        "select y.d from t x left join t y on y.d=1 order by y.d|int|CLA.005|false"})
    void needsProof(String sql,String type,String code,boolean expected){
        var hits=YearRangeRewriteTest.report(sql,type).findings().stream().filter(f->code.equals(f.code())).toList();
        assertEquals(expected?1:0,hits.size());
        for(var hit:hits){
            assertEquals(2,hit.evidence().size());
            for(var e:hit.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
        }
    }
    static final MetadataReader META=new MetadataReader(Map.of("film",Map.of("release_year","year","film_id","int","title","varchar")),
            Map.of("film",List.of()),List.of());
    List<Finding> fixed(String sql,String code){
        var r=MysqlAdvisor.report(SelectGuard.parse(sql),JsonPlanParser.parse("{\"query_block\":{\"message\":\"test\"}}"),AnalyzeOptions.DEFAULT,META);
        assertTrue(r.rewriteCandidates().isEmpty());
        return r.findings().stream().filter(h->code.equals(h.code())).toList();
    }
    @Test void upstreamSakilaFixturesKeepSingleValueAndMultiValueDistinct(){
        for(String clause:List.of("group by","order by")){
            String code=clause.equals("group by")?"GRP.001":"CLA.005";
            for(String predicate:List.of("release_year='2006'","release_year in ('2006')","release_year in ('2006','2007')")){
                String sql="select film_id,title from film where "+predicate+" "+clause+" release_year";
                var hits=fixed(sql,code);
                assertEquals(predicate.contains(",")?0:1,hits.size(),sql);
                if(!hits.isEmpty())assertEquals(predicate,hits.getFirst().evidence().get(1).value());
            }
        }
    }
    @Test void yearAndIntegerProofDoesNotSilentlyRelyOnLossyNumericCoercion(){
        for(String predicate:List.of("film_id in (3)","release_year=2006")){
            String column=predicate.split("[ =]")[0];
            assertEquals(1,fixed("select * from film where "+predicate+" order by "+column,"CLA.005").size());
        }
        for(String p:List.of("film_id='9007199254740993'","release_year='2006x'","release_year in (?)","title=10"))
            assertTrue(fixed("select * from film where "+p+" order by "+p.split("[ =]")[0],"CLA.005").isEmpty());
    }
    @Test void exactNumericStringBoundaryNeverAssumesAllBigintsFitInDouble(){
        for(String literal:List.of("'12'","'9007199254740991'"))
            assertEquals(1,fixed("select * from film where film_id="+literal+" order by film_id","CLA.005").size());
        for(String literal:List.of("'9007199254740992'","'9007199254740993'","'1x'","'1e2'"))
            assertTrue(fixed("select * from film where film_id="+literal+" order by film_id","CLA.005").isEmpty());
    }
    @Test void proofBelongsToTheWhereBlockAndPhysicalTableInstance(){
        String base="select x.film_id from film x left join film y on x.film_id=y.film_id";
        assertEquals(1,fixed(base+" where y.film_id=1 order by y.film_id","CLA.005").size());
        assertTrue(fixed(base+" where y.film_id=1 order by x.film_id","CLA.005").isEmpty());
        assertTrue(fixed(base+" and y.film_id=1 order by y.film_id","CLA.005").isEmpty());
        assertTrue(fixed("select * from film x where exists (select 1 from film y where x.film_id=1) order by x.film_id","CLA.005").isEmpty());
        String nested="select * from film x where exists (select y.film_id from film y where y.film_id=1 group by y.film_id)";
        assertEquals(1,fixed(nested,"GRP.001").size());
    }
    @Test void groupAndOrderUseDifferentPrecedenceForSameNamedProjection(){
        var sql="select 7 as film_id from film where film_id=1 ";
        assertEquals(1,fixed(sql+"group by film_id","GRP.001").size());
        assertTrue(fixed(sql+"order by film_id","CLA.005").isEmpty());
    }
    @Test void nullProofMustConstrainTheSameBoundColumnInTheWhereConjunction(){
        for(String clause:List.of("group by","order by")){
            String code=clause.equals("group by")?"GRP.001":"CLA.005";
            String base="select title from film where ";
            var hits=fixed(base+"film_id>0 and title is null "+clause+" title",code);
            assertEquals(1,hits.size());
            var proof=hits.getFirst().evidence().get(1);
            assertEquals("is_null",proof.metric());assertEquals("title is null",proof.value());
            for(String pred:List.of("title is not null","title is null or film_id=1","film_id is null"))
                assertTrue(fixed(base+pred+" "+clause+" title",code).isEmpty());
            String join="select x.title from film x left join film y on x.film_id=y.film_id and y.title is null ";
            assertTrue(fixed(join+clause+" y.title",code).isEmpty());
        }
    }
    @Test void noMetadataNoClaim(){
        var r=new MysqlAdvisor().analyzeExplain("select d from t where d=1 group by d","{\"query_block\":{\"message\":\"test\"}}");
        assertFalse(r.findings().stream().anyMatch(f->"GRP.001".equals(f.code())));
    }
}
