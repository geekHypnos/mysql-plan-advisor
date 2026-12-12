package advisor.core;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class DdlReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "CREATE TEMPORARY TABLE scratch(id int)|KEY.002 KEY.007 CLA.011 TBL.002 TBL.007 COL.005 COL.004",
        "CREATE TABLE ordinary(id int COMMENT 'TEMPORARY')|KEY.002 KEY.007 CLA.011 TBL.002 COL.004",
        "CREATE TABLE t(mode ENUM('a','b'), opts SET('a','b'), bits BIT(5))|KWR.002 KWR.003 KEY.002 KEY.007 CLA.011 TBL.002 COL.010 COL.005 COL.004",
        "CREATE TABLE t(body MEDIUMTEXT NOT NULL)|KEY.002 KEY.007 CLA.011 TBL.002 COL.011 COL.012 COL.005",
        "CREATE TABLE t(body BLOB NULL)|KEY.002 KEY.007 CLA.011 TBL.002 COL.011 COL.005 COL.014",
        "CREATE TABLE t(body TEXT COMMENT 'NOT NULL')|KEY.002 KEY.007 CLA.011 TBL.002",
        "CREATE TABLE t(ts TIMESTAMP(3))|KWR.003 KEY.002 KEY.007 CLA.011 TBL.002 COL.013 COL.019 COL.005 COL.004",
        "CREATE TABLE t(ts TIMESTAMP(0) DEFAULT CURRENT_TIMESTAMP)|KWR.003 KEY.002 KEY.007 CLA.011 TBL.002 COL.005",
        "CREATE TABLE t(ts DATETIME(6))|KWR.003 KEY.002 KEY.007 CLA.011 TBL.002 COL.019 COL.005 COL.004",
        "ALTER TABLE t ADD COLUMN ts TIMESTAMP(6)|KWR.003 COL.013 COL.019 COL.005 COL.004",
        "ALTER TABLE t MODIFY COLUMN v BIT(1)|COL.010 COL.005 COL.004",
        "ALTER TABLE t DROP COLUMN c|ALT.003","ALTER TABLE t DROP c|ALT.003",
        "ALTER TABLE t DROP INDEX ix|ALT.004","ALTER TABLE t DROP PRIMARY KEY|ALT.004",
        "ALTER TABLE t ADD COLUMN ordinary INT|COL.005 COL.004"})
    void auditOnly(String sql,String codes){
        var sdk=new MysqlAdvisor();
        var findings=sdk.reviewMutationSql(sql);
        assertEquals(codes.equals("none")?Set.of():Set.of(codes.split(" ")),findings.stream().map(Finding::code).collect(Collectors.toSet()));
        for(var f:findings){
            var e=f.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
        }
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,sql));
    }
}
