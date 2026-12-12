package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class LiteralAndSourceReviewTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "SELECT * FROM t WHERE 'a'='a'|RES.007|'a'='a'","SELECT * FROM t WHERE '🐱'!='🐱'|RES.006|'🐱'!='🐱'",
        "SELECT * FROM t WHERE 'a'|RES.006|'a'","SELECT * FROM t WHERE 'a'|RES.007|-",
        "SELECT * FROM t WHERE '0'|RES.006|'0'","SELECT * FROM t WHERE '2'|RES.007|'2'",
        "SELECT * FROM t WHERE 'a'!=1|RES.007|'a'!=1","SELECT * FROM t WHERE 0='abc'|RES.007|0='abc'",
        "SELECT * FROM t WHERE 'A'='a'|RES.007|-","SELECT * FROM t WHERE 'A'='a'|RES.006|-",
        "SELECT * FROM t WHERE '1abc'|RES.007|-","SELECT * FROM t WHERE '1e-9999'|RES.007|-",
        "SELECT * FROM t WHERE x=?|RES.007|-",
        "SELECT * FROM t WHERE amount=0.00001|COL.009|0.00001","SELECT * FROM t WHERE amount=2E-5|COL.009|2E-5",
        "SELECT * FROM t WHERE -1.2=amount|COL.009|1.2",
        "SELECT * FROM t WHERE amount=+2E-5|COL.009|2E-5",
        "SELECT * FROM t WHERE 0.01<amount|COL.009|0.01","SELECT 0.00001 FROM t|COL.009|-",
        "SELECT * FROM t WHERE amount='0.00001'|COL.009|-","SELECT * FROM t WHERE amount=1|COL.009|-",
        "INSERT INTO t (v) VALUES (2), (0.00001)|COL.009|0.00001",
        "INSERT INTO t (v) VALUES (?)|COL.009|-","INSERT INTO t (v) VALUES ('0.002')|COL.009|-",
        "INSERT INTO t(v) SELECT src.v FROM src|CLA.001|SELECT src.v FROM src",
        "INSERT INTO t(v) SELECT src.v FROM src WHERE v=1|CLA.001|-",
        "INSERT INTO t(v) SELECT 1 FROM DUAL|CLA.001|-","INSERT INTO t(v) VALUES (1)|CLA.001|-"})
    void conditionAndOriginalEvidence(String sql,String code,String expected){
        var hits=(sql.startsWith("SELECT")?sdk.reviewSql(sql):sdk.reviewMutationSql(sql)).stream().filter(f->f.code().equals(code)).toList();
        if(expected.equals("-")){assertTrue(hits.isEmpty(),hits.toString());return;}
        assertEquals(1,hits.size());
        var e=hits.getFirst().evidence().getFirst();
        assertEquals(expected,e.value());assertEquals(expected,sql.substring(e.span().start(),e.span().end()));
    }
    @Test void diagnosticsSeparateApproximateFromExactWithoutChangingSql(){
        var exact=sdk.reviewSql("SELECT x FROM t WHERE x=2.34").stream().filter(f->f.code().equals("COL.009")).findFirst().orElseThrow();
        var approx=sdk.reviewSql("SELECT x FROM t WHERE x=2.34e0").stream().filter(f->f.code().equals("COL.009")).findFirst().orElseThrow();
        assertTrue(exact.message().contains("精确"));assertTrue(approx.message().contains("近似"));
        assertThrows(IllegalArgumentException.class,()->sdk.removeTrueFilters("SELECT x FROM t WHERE 'abc'!=1"));
    }
}
