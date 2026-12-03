package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class IntegerWidthTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void editsOnlyColumnTypeWidths(){
        String sql="CREATE TABLE t (a INT(4), b INTEGER(9) UNSIGNED, c BIGINT, d BIGINT(18), "+
                "s VARCHAR(8) COMMENT 'BIGINT(2),🐱', PRIMARY KEY (a,b)) ENGINE=InnoDB;";
        var r=sdk.normalizeIntegerWidths(sql,true);
        assertEquals(sql.replace("INT(4)","INT(10)").replace("INTEGER(9)","INTEGER(10)").replace("c BIGINT,","c BIGINT(20),").replace("(18)","(20)"),r.candidateSql());
        assertEquals(4,r.evidence().size());
    }
    @ParameterizedTest @ValueSource(strings={"create table t (a int(11), b int(10), c int, d bigint(20))",
        "create table t (a int(5) zerofill)","alter table t add a int(4)",
        "create table t like u","create table t (a int(3)); drop table t","create table t (a int(3) /*!80000 ZEROFILL */)"})
    void noCandidate(String sql){assertThrows(IllegalArgumentException.class,()->sdk.normalizeIntegerWidths(sql,true));}
    @Test void requiresVersionAndFormatContract(){
        assertThrows(IllegalArgumentException.class,()->sdk.normalizeIntegerWidths("create table t (a bigint)",false));
    }
}
