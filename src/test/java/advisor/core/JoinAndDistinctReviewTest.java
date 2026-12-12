package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class JoinAndDistinctReviewTest {
    @org.junit.jupiter.api.Test void unspecifiedDefaultDatabaseIsNotProofOfACrossSchemaJoin(){
        var sdk=new MysqlAdvisor();
        var possible=sdk.reviewSql("SELECT id FROM d1.a JOIN b USING(id)").stream().filter(f->f.code().equals("JOI.008")).findFirst().orElseThrow();
        assertTrue(possible.message().contains("默认"));assertTrue(possible.message().contains("无法确认"));
        var certain=sdk.reviewSql("SELECT a.id FROM d1.a JOIN d2.b USING(id) JOIN c USING(id)").stream()
                .filter(f->f.code().equals("JOI.008")).findFirst().orElseThrow();
        assertTrue(certain.message().contains("多个显式"));
    }
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "SELECT COUNT(CONCAT(a,b)) FROM t|true|false",
        "SELECT COUNT(DISTINCT a,b) FROM t|true|true",
        "SELECT COUNT(a /* , */) FROM t|false|false",
        "SELECT COUNT(CAST(a AS CHAR)) FROM t|true|false",
        "SELECT COUNT(',') FROM t|true|false"})
    void countCommaIsOnlyACompatibilityHeuristic(String sql,boolean fixed,boolean nativeExpected){
        for(boolean policy:new boolean[]{true,false}){
            var hits=OfflineReview.review(sql,ReviewLimits.DEFAULT,policy).stream().filter(f->f.code().equals("DIS.002")).toList();
            assertEquals((policy?fixed:nativeExpected)?1:0,hits.size());
        }
    }
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "select a.id from a,b,c,d,e,f|JOI.005|true","select a.id from a,b,c,d,e|JOI.005|false",
        "select a.id from a,b,c,d,e,a x|JOI.005|false",
        "select a.id from d1.a join d2.b on a.id=b.id|JOI.008|true",
        "select a.id from d1.a join b on a.id=b.id|JOI.008|true",
        "select a.id from a join b on a.id=b.id|JOI.008|false",
        "select a.id from d1.a join d1.b on a.id=b.id|JOI.008|false",
        "select a.id from d1.a join (select id from b) q on a.id=q.id|JOI.008|false",
        "select a.id from d1.a where exists(select id from d2.b)|JOI.008|false",
        "select distinct a.id from a,b where a.id=b.id|SUB.003|true","select distinct id from t|SUB.003|false",
        "select id from t where id in (select id from u limit 1)|SUB.005|true",
        "select id from t where id in (select id from u) limit 1|SUB.005|false",
        "select id from t where id!=1|STA.001|true","select id from t where id<>1|STA.001|false",
        "select '!=' from t|STA.001|false",
        "select distinct count(distinct a), count(distinct b), count(distinct c), count(distinct d), count(distinct e) from t|DIS.001|true",
        "select distinct 'distinct', count(distinct a),count(distinct b),count(distinct c),count(distinct d) from t|DIS.001|false"})
    void check(String sql,String code,boolean expected){
        var hits=new MysqlAdvisor().reviewSql(sql).stream().filter(f->code.equals(f.code())).toList();
        assertEquals(expected?1:0,hits.size());
        for(var f:hits){var e=f.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));}
    }
}
