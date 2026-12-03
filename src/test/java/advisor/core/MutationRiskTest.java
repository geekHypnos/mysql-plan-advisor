package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class MutationRiskTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "UPDATE t JOIN u ON t.id=u.id SET t.x=u.x|JOI.007|true",
        "DELETE t FROM t JOIN u ON t.id=u.id|JOI.007|true",
        "DELETE FROM t WHERE id IN (SELECT id FROM u)|JOI.007|false",
        "UPDATE t SET x=2 AND y=3 WHERE id=1|RES.005|true",
        "UPDATE t SET x=(2 AND y=3) WHERE id=1|RES.005|true",
        "UPDATE t SET x=2,y=3 WHERE a=1 AND b=2|RES.005|false",
        "UPDATE t SET x='AND y=3'|RES.005|false",
        "DELETE FROM t WHERE id=2|SEC.003|true","DROP TABLE IF EXISTS db.t|SEC.003|true",
        "DROP VIEW v|SEC.003|true","DROP DATABASE demo|SEC.003|true","TRUNCATE TABLE t|SEC.003|true",
        "UPDATE t SET x='DROP TABLE t'|SEC.003|false"})
    void detectsStatementNotText(String sql,String code,boolean expected){
        var sdk=new MysqlAdvisor();
        var hits=sdk.reviewMutationSql(sql).stream().filter(f->code.equals(f.code())).toList();
        assertEquals(expected?1:0,hits.size());
        for(var hit:hits){var e=hit.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));}
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,sql));
    }
}
