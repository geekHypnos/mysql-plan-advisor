package advisor.core;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class SubqueryReviewTest {
    private final MysqlAdvisor sdk=new MysqlAdvisor();
    private void check(List<Finding> report,String sql,String code,String fragment){
        var hits=report.stream().filter(f->code.equals(f.code())).toList();
        if(fragment.equals("-")){assertTrue(hits.isEmpty());return;}
        assertEquals(1,hits.size());
        var evidence=hits.getFirst().evidence().getFirst();
        assertEquals(fragment,evidence.value());assertEquals(fragment,sql.substring(evidence.span().start(),evidence.span().end()));
    }
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "SELECT x FROM t WHERE x IN (select x from u)|SUB.001|(select x from u)",
        "SELECT s,p,d FROM tab WHERE p.p_id = (SELECT s.p_id FROM tab WHERE s.c_id = 100996 AND s.q = 1 )|SUB.001|(SELECT s.p_id FROM tab WHERE s.c_id = 100996 AND s.q = 1 )",
        "select x from t where x=(select x from u limit 1)|SUB.001|(select x from u limit 1)",
        "select x from t where exists((select 1 from u))|SUB.001|((select 1 from u))",
        "select id from (select x as id from u) q|SUB.001|(select x as id from u)",
        "select x from t where x>all(select x from v)|SUB.001|(select x from v)",
        "select x from t join lateral (select max(t.x) as n) d on true|SUB.006|max(t.x)",
        "select x from t order by (select x from v limit 1)|SUB.001|(select x from v limit 1)",
        "select x from t where x in (select max(x) from v)|SUB.006|max(x)",
        "select 1 from (select x from v order by rand()) d|SUB.006|rand()",
        "select max(x) from t where x in (select x from u)|SUB.006|-",
        "select * from (select id from t limit 3) d|SUB.006|-",
        "select x from t where x in (1,2,3)|SUB.001|-","select '(select max(x))' from t|SUB.001|-",
        "(select x from t) union all (select y from u)|SUB.001|-",
        "with c as (select max(x) as x from u) select x from c|SUB.001|-",
        "with c as (select max(x) as x from u) select x from c|SUB.006|-",
        "with c as (select x from u where exists(select 1 from v)) select x from c|SUB.001|(select 1 from v)"})
    void selectEvidence(String sql,String code,String expected){check(sdk.reviewSql(sql),sql,code,expected);}

    @ParameterizedTest @CsvSource(delimiter='|',value={
        "update t set x=(select max(y) from u)|SUB.006|max(y)",
        "delete from t where x in (select x from u)|SUB.001|(select x from u)",
        "insert into t select (select x from u)|SUB.001|(select x from u)",
        "insert into t (select max(x) from u)|SUB.001|-",
        "replace into t(x) values ((select max(a) from v))|SUB.006|max(a)",
        "create table r as select (select x from u)|SUB.001|(select x from u)",
        "create view report_view as select x from t where x in (select x from u)|SUB.001|(select x from u)",
        "create table r as select max(x) as v from u|SUB.001|-"})
    void mutationsAndDefinitionsAreOnlyInspected(String sql,String code,String expected){check(sdk.reviewMutationSql(sql),sql,code,expected);}

    @Test void countsSiblingSubqueriesNotJustTheLongestPath(){
        String four="select (select 1),(select 2),(select 3),(select 4)";
        check(sdk.reviewSql(four),four,"SUB.004","-");
        String five=four+",(select 5)";
        check(sdk.reviewSql(five),five,"SUB.004","(select 5)");
    }
    @Test void redundantParenthesesDoNotAddSubqueries(){
        String sql="select ((select 1)),((select 2)),((select 3)),((select 4))";
        check(sdk.reviewSql(sql),sql,"SUB.004","-");
    }
}
