package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class SchemaNameReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "create table tbl (`select` int)|KWR.002|true","create table `SeLeCt`(a int)|KWR.002|true",
        "alter table tbl add column `select` varchar(10)|KWR.002|true",
        "alter table tbl change a `group` int|KWR.002|true",
        "create table t(`vitess_keyspaces` int)|KWR.002|true",
        "create table tbl(a int comment 'select')|KWR.002|false","alter table `select` add safe_col int|KWR.002|false",
        "create table tbl(people int)|KWR.003|true","create table people(a int)|KWR.003|true",
        "alter table t add people varchar(10)|KWR.003|true","alter table t modify products int|KWR.003|true",
        "create table t(children int)|KWR.003|true","create table t(roles int)|KWR.003|true",
        "create table t(feet int)|KWR.003|true","create table t(teeth int)|KWR.003|true",
        "create table t(person int)|KWR.003|false","create table t(series int)|KWR.003|false",
        "create table t(status int)|KWR.003|false","create table t(news int)|KWR.003|false",
        "alter table people add person int|KWR.003|false",
        "create table test(id int,name varchar(20) not null,password varchar(200) not null)|SEC.002|true",
        "alter table test add column password varchar(200) not null|SEC.002|true",
        "alter table t change old_col acct_pwd varbinary(80)|SEC.002|true",
        "create table t(login_password text)|SEC.002|true",
        "create table t(pwd_count int,description varchar(200))|SEC.002|false",
        "create table t(v varchar(200) comment 'password')|SEC.002|false"})
    void checksOnlyDeclaredObjects(String sql,String code,boolean on){
        var hits=new MysqlAdvisor().reviewMutationSql(sql).stream().filter(f->f.code().equals(code)).toList();
        assertEquals(on,!hits.isEmpty());
        for(var f:hits){
            var e=f.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
        }
    }
    @Test void credentialFindingNeverCopiesDefaults(){
        String sql="CREATE TABLE t(password varchar(40) DEFAULT 'not-for-reports')";
        var hit=new MysqlAdvisor().reviewMutationSql(sql).stream().filter(f->f.code().equals("SEC.002")).findFirst().orElseThrow();
        assertFalse(hit.toString().contains("not-for-reports"));
    }
}
