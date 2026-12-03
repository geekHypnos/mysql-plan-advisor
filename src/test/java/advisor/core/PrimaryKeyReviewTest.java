package advisor.core;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class PrimaryKeyReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "CREATE TABLE t(id INT COMMENT 'PRIMARY KEY')|KEY.002 KEY.007",
        "CREATE TABLE t(id INT UNIQUE)|KEY.007","CREATE TABLE t(id INT, UNIQUE KEY uk_id(id))|KEY.007",
        "CREATE TABLE t(id INT UNSIGNED PRIMARY KEY AUTO_INCREMENT)|none",
        "CREATE TABLE t(`ID` BIGINT UNSIGNED AUTO_INCREMENT, PRIMARY KEY(`id`))|none",
        "CREATE TABLE t(id INT UNSIGNED PRIMARY KEY)|KEY.001",
        "CREATE TABLE t(id INT AUTO_INCREMENT PRIMARY KEY)|KEY.007",
        "CREATE TABLE t(id VARCHAR(10) PRIMARY KEY)|KEY.007",
        "CREATE TABLE t(a INT,b INT,PRIMARY KEY(a,b))|KEY.007",
        "CREATE TABLE t LIKE src|none","CREATE TABLE t AS SELECT id FROM src|none",
        "CREATE TABLE t(id INT /*!80000 PRIMARY KEY */)|none"})
    void reviewKeyContract(String sql,String expected){
        var hits=new MysqlAdvisor().reviewMutationSql(sql).stream().map(Finding::code)
            .filter(Set.of("KEY.001","KEY.002","KEY.007")::contains).collect(Collectors.toSet());
        assertEquals(expected.equals("none")?Set.of():Set.of(expected.split(" ")),hits);
    }
}
