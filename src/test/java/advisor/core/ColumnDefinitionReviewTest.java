package advisor.core;

import java.util.stream.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class ColumnDefinitionReviewTest {
    boolean hit(String sql,String id){return new MysqlAdvisor().reviewMutationSql(sql).stream().anyMatch(f->id.equals(f.code()));}
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "id BIGINT AUTO_INCREMENT|COL.003|true","id BIGINT UNSIGNED AUTO_INCREMENT|COL.003|false",
        "i INT COMMENT 'DEFAULT'|COL.004|true","i INT DEFAULT NULL|COL.004|false",
        "i INT AUTO_INCREMENT|COL.004|false","i TEXT|COL.004|false",
        "c VARCHAR(8) DEFAULT 'COMMENT'|COL.005|true","c INT COMMENT '业务值'|COL.005|false",
        "c CHAR(8)|COL.008|true","c BINARY(8)|COL.008|true","c VARBINARY(8)|COL.008|false",
        "c VARCHAR(1024)|COL.017|false","c VARCHAR(1025)|COL.017|true"})
    void ddlColumn(String def,String id,boolean expected){
        assertEquals(expected,hit("CREATE TABLE t("+def+")",id));
        assertEquals(expected,hit("ALTER TABLE t ADD COLUMN "+def,id));
    }
    @Test void defaultColumnCountIsStrictlyAboveForty(){
        for(int n:new int[]{40,41}){
            String cols=IntStream.range(0,n).mapToObj(i->"c"+i+" INT").collect(Collectors.joining(","));
            assertEquals(n>40,hit("CREATE TABLE t("+cols+")","COL.006"));
        }
    }
}
