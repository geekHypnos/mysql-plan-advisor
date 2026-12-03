package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class AlterOptionsReviewTest {
    private final MysqlAdvisor sdk=new MysqlAdvisor();

    @ParameterizedTest @ValueSource(strings={"default character set 'utf8'","default character set='utf8'",
        "change a b bigint not null, default character set utf8","CHARACTER SET charset_name",
        "default collate = utf8_unicode_ci","default charset='utf8mb4' collate=utf8mb4_bin","charset = utf8mb4",
        "add v decimal(9,2), character set 'utf8mb4' collate 'utf8mb4_bin'"})
    void changingDefaultDoesNotConvertExistingColumns(String clause){
        String sql="ALTER TABLE db.t "+clause+";";
        var hit=sdk.reviewMutationSql(sql).stream().filter(f->f.code().equals("ALT.001")).findFirst().orElseThrow();
        assertTrue(hit.message().contains("默认"));assertTrue(hit.message().contains("不会转换"));
        var e=hit.evidence().getFirst();assertEquals("db.t",sql.substring(e.span().start(),e.span().end()));
    }

    @Test void explicitConversionGivesDifferentAdvice(){
        var hits=sdk.reviewMutationSql("ALTER TABLE t CONVERT TO CHARACTER SET utf8 COLLATE utf8_unicode_ci");
        var hit=hits.stream().filter(f->f.code().equals("ALT.001")).findFirst().orElseThrow();
        assertTrue(hit.message().contains("已有字符列"));assertFalse(hit.message().contains("不会转换"));
    }

    @ParameterizedTest @ValueSource(strings={"MODIFY a TEXT CHARACTER SET utf8","CHANGE c1 c1 TEXT CHARACTER SET utf8",
        "ADD note varchar(100) COMMENT 'x, DEFAULT CHARACTER SET utf8'","ADD c int COMMENT 'DROP FOREIGN KEY f'"})
    void columnClausesAndLiteralTextAreNotTableOptions(String clause){
        assertFalse(sdk.reviewMutationSql("alter table t "+clause).stream()
                .anyMatch(f->f.code().equals("ALT.001") || f.code().equals("ALT.004")));
    }

    @Test void foreignKeyDropIsNotColumnDrop(){
        String sql="ALTER TABLE `db`.`t` ADD v DECIMAL(9,2), DROP FOREIGN KEY `f-order`, DROP COLUMN c";
        var hits=sdk.reviewMutationSql(sql);
        assertEquals(1,hits.stream().filter(f->f.code().equals("ALT.004")).count());
        assertEquals(1,hits.stream().filter(f->f.code().equals("ALT.003")).count());
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,sql));
    }

    @ParameterizedTest @ValueSource(strings={"default character set 'utf8'; DROP TABLE t","DROP FOREIGN KEY",
        "DROP FOREIGN KEY fk; DROP TABLE t","DEFAULT CHARACTER SET 'utf8, drop column c'"})
    void noFallbackForIncompleteOrUnsafeShape(String clause){
        assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql("ALTER TABLE t "+clause));
    }
}
