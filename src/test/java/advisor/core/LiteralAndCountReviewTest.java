package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class LiteralAndCountReviewTest {
    @ParameterizedTest @CsvSource(delimiter='~',quoteCharacter='^',value={
        "SELECT * FROM events WHERE ts < 2018-01-10~LIT.002~2018-01-10",
        "SELECT '🍊',18 - 01 - 7~LIT.002~18 - 01 - 7",
        "UPDATE t SET end_date=2024-12-19 WHERE id=1~LIT.002~2024-12-19",
        "SELECT * FROM t WHERE ts=DATE '2018-01-10'~LIT.002~-",
        "SELECT 1 /* 2024-12-19 */~LIT.002~-","SELECT `2024-12-19` FROM t~LIT.002~-",
        "SELECT x-2024-12-19 FROM t~LIT.002~-","SELECT 20181-01-10~LIT.002~-",
        "INSERT INTO tbl(ip,name) VALUES('192.0.306.122','test')~LIT.001~192.0.306.122",
        "select '🐱', '192.0.2.4:8080'~LIT.001~192.0.2.4","select 'version:192.0.2.140'~LIT.001~-",
        "select '192.0.2'~LIT.001~-","select `192.0.2.140` from t~LIT.001~-",
        "select a||coalesce(b,'') from t~FUN.003~||","update t set a='x'||b~FUN.003~||",
        "select '||'~FUN.003~-","select 1 /* || */~FUN.003~-",
        "select a from t where x or y~FUN.003~-",
        "select id from t where t.col_id REGEXP '[[:<:]]12[[:>:]]'~LIT.003~t.col_id",
        "delete from t where `tag_ID` rlike ?~LIT.003~`tag_ID`",
        "select id from t where note regexp 'id regexp'~LIT.003~-",
        "select id from t where col_id like '%2%'~LIT.003~-",
        "create table t(tag_id varchar(70))~LIT.003~tag_id","alter table t add user_id text~LIT.003~user_id",
        "create table t(id int, note text)~LIT.003~-",
        "select count(*) from t where c2<10000 group by c3~FUN.002~count(*)",
        "select count(t.x) from t where active=1~FUN.002~count(t.x)",
        "select count(1) from t where id=?~FUN.002~count(1)",
        "select count(*) from t~FUN.002~-","select count(distinct x) from t where y=1~FUN.002~-",
        "select count(*) from t having count(*)>1~FUN.002~-",
        "select (select count(*) from u) from t where x=1~FUN.002~-",
        "select 'count(*)' from t where x=1~FUN.002~-",
        "select x from t where exists (select 1 from u where u.x=t.x having count(*)>0)~FUN.002~count(*)",
        "create view v as select count(*) from u where x>1~FUN.002~count(*)",
        "create table t(ip varchar(20) default '192.0.2.1')~LIT.001~192.0.2.1",
        "alter table t add ip varchar(20) default '192.0.2.2'~LIT.001~192.0.2.2",
        "select '192.0.2.1', '192.0.2.2'~LIT.001~192.0.2.1",
        "select INET_ATON('192.0.2.1')~LIT.001~192.0.2.1",
        "select x from t where liquid regexp 'x'~LIT.003~-",
        "create table t(ip varchar(20) comment '192.0.2.1')~LIT.001~-",
        "create table t(id int) comment='192.0.2.1'~LIT.001~-",
        "select x from t where comment='192.0.2.1'~LIT.001~192.0.2.1",
        "create view v as select x from t where comment='192.0.2.1'~LIT.001~192.0.2.1"})
    void diagnosesAtOriginalSpan(String sql,String code,String expected){
        var sdk=new MysqlAdvisor();
        var report=sql.regionMatches(true,0,"select",0,6)?sdk.reviewSql(sql):sdk.reviewMutationSql(sql);
        var hits=report.stream().filter(f->code.equals(f.code())).toList();
        if(expected.equals("-")){assertTrue(hits.isEmpty());return;}
        assertEquals(1,hits.size());
        var e=hits.getFirst().evidence().getFirst();
        assertEquals(expected,e.value());assertEquals(expected,sql.substring(e.span().start(),e.span().end()));
    }
}
