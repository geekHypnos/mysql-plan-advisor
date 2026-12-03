package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class TablePolicyTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "CREATE TABLE t(id int)|TBL.002|true","CREATE TABLE t(id int) ENGINE=MyISAM|TBL.002|true",
        "CREATE TABLE t(id int) ENGINE=innodb|TBL.002|false","CREATE TABLE t(id int COMMENT 'table comment')|CLA.011|true",
        "CREATE TABLE t(id int) COMMENT='purpose'|CLA.011|false","CREATE TABLE t(id int) AUTO_INCREMENT=1|TBL.004|false",
        "CREATE TABLE t(id int) AUTO_INCREMENT=2|TBL.004|true","CREATE TABLE t(id int) COMMENT='AUTO_INCREMENT=99'|TBL.004|false",
        "CREATE TABLE t(id int) DEFAULT CHARACTER SET latin1|TBL.005|true","CREATE TABLE t(id int) CHARSET=utf8mb4|TBL.005|false",
        "CREATE TABLE t(id int)|TBL.005|false","CREATE TABLE `dual`(id int)|TBL.003|true","CREATE TABLE dual_log(id int)|TBL.003|false",
        "CREATE OR REPLACE VIEW v AS SELECT 1 AS n|TBL.006|true","CREATE TABLE t(id int COMMENT 'CREATE VIEW v')|TBL.006|false",
        "CREATE TABLE t LIKE u|CLA.011|false","CREATE TABLE t(id int) ROW_FORMAT=DYNAMIC|TBL.002|false"})
    void policy(String sql,String code,boolean expected){
        var findings=new MysqlAdvisor().reviewMutationSql(sql);
        assertEquals(expected,findings.stream().anyMatch(f->code.equals(f.code())));
        for(var f:findings)for(var e:f.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
    }
}
