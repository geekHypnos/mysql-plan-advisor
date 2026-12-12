package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class OfflineBlockReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "SELECT id id FROM t|ALI.001|true","SELECT id AS alias FROM t AS x|ALI.001|false",
        "SELECT t.id AS id FROM t|ALI.003|true","SELECT id FROM t AS t|ALI.003|true",
        "SELECT id AS x FROM t AS y|ALI.003|false",
        "SELECT id FROM t ORDER BY a,b DESC|CLA.007|true","SELECT id FROM t ORDER BY a,b ASC|CLA.007|false",
        "SELECT col FROM tbl ORDER BY col DESC,col2 ASC|KEY.008|true",
        "SELECT col FROM tbl ORDER BY col,col2|KEY.008|false",
        "SELECT col FROM tbl ORDER BY coalesce(col,col2) DESC|KEY.008|false",
        "SELECT col FROM tbl WHERE col IN (SELECT col FROM x ORDER BY col DESC) ORDER BY col ASC|KEY.008|false",
        "SELECT a FROM t GROUP BY a|CLA.008|true","SELECT a FROM t GROUP BY a ORDER BY a|CLA.008|false",
        "SELECT a.id FROM a,b JOIN c ON b.id=c.id|JOI.001|true",
        "SELECT a.id FROM a JOIN b ON a.id=b.id|JOI.001|false",
        "SELECT a.id FROM t a JOIN t b ON a.id=b.id|JOI.002|true",
        "SELECT a.id FROM db1.t a JOIN db2.t b ON a.id=b.id|JOI.002|false",
        "SELECT id FROM t WHERE id IN (SELECT id FROM t)|JOI.002|false"})
    void check(String sql,String rule,boolean expected){
        assertEquals(expected,new MysqlAdvisor().reviewSql(sql).stream().anyMatch(f->f.code().equals(rule)));
    }
}
