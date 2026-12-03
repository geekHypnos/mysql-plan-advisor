package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class OfflineGroupingReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "SELECT id FROM t ORDER BY RAND(7)|CLA.002|RAND(7)",
        "SELECT id FROM t UNION SELECT id FROM s ORDER BY rand()|CLA.002|rand()",
        "SELECT id FROM t GROUP BY 1|CLA.004|1",
        "SELECT id FROM t ORDER BY 1 DESC|CLA.005|1",
        "SELECT id FROM t GROUP BY id HAVING count(*) > 2|CLA.013|count(*) > 2",
        "SELECT count(DISTINCT id, v) FROM t|DIS.002|count(DISTINCT id, v)",
        "SELECT DISTINCT t.* FROM t|DIS.003|t.*"})
    void locatesClause(String sql,String code,String fragment){
        var hits=new MysqlAdvisor().reviewSql(sql).stream().filter(f->f.code().equals(code)).toList();
        assertEquals(1,hits.size());
        var span=hits.getFirst().evidence().getFirst().span();
        assertEquals(fragment,sql.substring(span.start(),span.end()));
    }
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "SELECT rand() FROM t ORDER BY id|CLA.002","SELECT id FROM t GROUP BY id|CLA.004",
        "SELECT 1 FROM t ORDER BY id|CLA.005","SELECT count(*) FROM t WHERE id>2|CLA.013",
        "SELECT count(DISTINCT concat(id,v)) FROM t|DIS.002","SELECT DISTINCT t.* FROM t JOIN s ON s.id=t.id|DIS.003"})
    void avoidsFalsePositives(String sql,String code){
        assertTrue(new MysqlAdvisor().reviewSql(sql).stream().noneMatch(f->f.code().equals(code)));
    }
}
