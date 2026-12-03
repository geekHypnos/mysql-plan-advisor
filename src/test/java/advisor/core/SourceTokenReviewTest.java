package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class SourceTokenReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "select col as 列 from tb|KWR.004|列",
        "select '🍊', col as `列` from tb|KWR.004|`列`",
        "create index `城市` on db.t(a)|KWR.004|`城市`",
        "drop database `普通`|KWR.004|`普通`",
        "select '列' as c|KWR.004|-","select col as c from tb /* 列 */|KWR.004|-",
        "create table `tbl-name` (a int)|STA.004|`tbl-name`","create table `tbl `(a int)|STA.004|`tbl `",
        "create table t__bl(a int)|STA.004|t__bl","select `myField` from t|STA.004|`myField`",
        "select `my_field` from t|STA.004|-","select myField from t|STA.004|-",
        "select '__' from t /* a__b */|STA.004|-","create table t(a int comment 'Bad-Name')|STA.004|-",
        "select * from sakila. film|STA.002|sakila. film","select film. length from film|STA.002|film. length",
        "select `t`.  `x` from t|STA.002|`t`.  `x`","select t. * from t|STA.002|t. *",
        "select t.x from t|STA.002|-","select 0.1, 'db. t' from x|STA.002|-",
        "select t./*gap*/ x from t|STA.002|-","select x from t /*db. t*/|STA.002|-",
        "select c1 from tab where c4 is null or c4<>1|COL.011|null",
        "select '🍋' from t where (a+b) is /* gap */ not null and k=?|ARG.006|(a+b) is /* gap */ not null",
        "select c1 from tab where a+b is null or c4<>1|ARG.006|a+b is null",
        "create table t(v int not NULL)|COL.011|NULL","update t set v=NULL where k=?|COL.011|NULL",
        "select coalesce(x,null) from t|COL.011|null","select 'null',`null` from t /* null */|COL.011|-",
        "select x from t where x=0|COL.011|-",
        "CREATE TABLE t(a int,INDEX(a), v int DEFAULT NULL)|COL.011|NULL",
        "CREATE TABLE t(a int,INDEX(a), KEY _advisor_unnamed_(a))|STA.004|-"})
    void locatesRealTokenOnly(String sql,String code,String expected){
        var sdk=new MysqlAdvisor();
        var all=sql.regionMatches(true,0,"select",0,6)?sdk.reviewSql(sql):sdk.reviewMutationSql(sql);
        var hits=all.stream().filter(f->f.code().equals(code)).toList();
        if(expected.equals("-")){assertTrue(hits.isEmpty());return;}
        assertEquals(1,hits.size());
        var e=hits.getFirst().evidence().getFirst();assertEquals(expected,e.value());
        assertEquals(expected,sql.substring(e.span().start(),e.span().end()));
    }
}
