package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class StaticReplayGapTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "SELECT a FROM t LIMIT 1 OFFSET 1001|CLA.003|1001","SELECT a FROM t LIMIT 2000,1|CLA.003|2000",
        "SELECT a FROM t LIMIT 1000,9|CLA.003|-","SELECT a FROM t LIMIT 2000|CLA.003|-",
        "SELECT a FROM t LIMIT ? OFFSET ?|CLA.003|-","SELECT a FROM t WHERE EXISTS (SELECT 1 FROM u LIMIT 1002,1)|CLA.003|1002",
        "SELECT SUM(1) FROM t|FUN.006|SUM(1)","SELECT coalesce(SUM(1),0) FROM t|FUN.006|-",
        "SELECT * FROM t WHERE id LIKE 1|ARG.002|id LIKE 1","SELECT * FROM t WHERE id NOT LIKE 1|ARG.002|-",
        "SELECT * FROM t WHERE id LIKE ?|ARG.002|-",
        "SELECT id FROM (a,b) JOIN b ON a.id=b.id|JOI.002|b",
        "SELECT id FROM (a,b) JOIN c ON a.id=c.id|JOI.002|-",
        "SELECT id FROM (a,b) JOIN (SELECT id FROM a) x ON a.id=x.id|JOI.002|-",
        "SELECT * FROM (a,b,c) JOIN (d,e,f) ON a.id=d.id|JOI.005|hit",
        "SELECT * FROM (a,b,c) JOIN (d,e,a x) ON a.id=d.id|JOI.005|-"})
    void localEntryMatchesConditionAndSourceEvidence(String sql,String code,String evidence){
        var hits=new MysqlAdvisor().reviewSql(sql).stream().filter(f->code.equals(f.code())).toList();
        if("-".equals(evidence))assertTrue(hits.isEmpty(),hits.toString());
        else{
            assertEquals(1,hits.size());var e=hits.getFirst().evidence().getFirst();
            assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
            if(!"hit".equals(evidence))assertEquals(evidence,e.value());
        }
    }
}
