package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class ColumnPolicyTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "CREATE TABLE t(a TEXT,b BLOB,c LONGTEXT)|COL.007|true","CREATE TABLE t(a TEXT,b BLOB)|COL.007|false",
        "CREATE TABLE t(a FLOAT)|COL.009|true","ALTER TABLE t MODIFY a DECIMAL(8,2)|COL.009|true","CREATE TABLE t(a BIGINT)|COL.009|false",
        "CREATE TABLE t(a VARCHAR(9) CHARACTER SET utf8mb4)|COL.014|true","ALTER TABLE t ADD a VARCHAR(9) COLLATE utf8mb4_bin|COL.014|true",
        "CREATE TABLE t(a VARCHAR(9)) DEFAULT CHARSET=utf8mb4|COL.014|false",
        "CREATE TABLE t(a BINARY(8))|COL.014|true","CREATE TABLE t(a VARBINARY(8))|COL.014|true",
        "CREATE TABLE t(a TINYBLOB)|COL.014|true","CREATE TABLE t(a BLOB)|COL.014|true",
        "ALTER TABLE t ADD a LONGBLOB|COL.014|true","CREATE TABLE t(a MEDIUMBLOB)|COL.014|true",
        "CREATE TABLE t(a JSON)|COL.014|true","CREATE TABLE t(a BIT(3))|COL.014|false",
        "CREATE TABLE t(a TEXT)|COL.014|false","CREATE TABLE t(a VARCHAR(8) BINARY)|COL.014|false",
        "CREATE TABLE t(a TEXT DEFAULT 'NULL')|COL.015|true","CREATE TABLE t(a TEXT DEFAULT NULL)|COL.015|false",
        "CREATE TABLE t(a TEXT DEFAULT (NULL))|COL.015|false","CREATE TABLE t(a BLOB)|COL.015|false","CREATE TABLE t(a INT(8))|COL.016|true","ALTER TABLE t ADD a BIGINT(19)|COL.016|true",
        "CREATE TABLE t(a INT(10), b INTEGER(11), c BIGINT(20), d INT)|COL.016|false",
        "CREATE TABLE t(flag BOOLEAN)|COL.018|true","CREATE TABLE t(flag INT COMMENT 'BOOLEAN')|COL.018|false"})
    void check(String sql,String code,boolean expected){
        var hits=new MysqlAdvisor().reviewMutationSql(sql).stream().filter(f->code.equals(f.code())).toList();
        assertEquals(expected,!hits.isEmpty());
        for(var hit:hits){var e=hit.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));}
    }
}
