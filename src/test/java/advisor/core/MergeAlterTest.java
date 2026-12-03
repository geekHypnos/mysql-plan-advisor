package advisor.core;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MergeAlterTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void returnsCompletePendingCandidateInOriginalOrder(){
        var c=sdk.mergeAlter("ALTER TABLE app.orders ADD COLUMN `x` INT;\nALTER TABLE app.orders ADD y DECIMAL(8, 2) NULL;");
        assertEquals("PENDING_VALIDATION",c.status());
        assertEquals("ALTER TABLE app.orders ADD COLUMN `x` INT, ADD y DECIMAL(8, 2) NULL;",c.candidateSql());
        assertFalse(c.preconditions().isEmpty());
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,c.candidateSql()));
    }
    @Test void terminalTableRenameIsExplicitAndDoesNotRetargetLaterOperations(){
        String first="ALTER TABLE t ADD x INT; ";
        for(String rename:List.of("RENAME TO next_t","RENAME AS next_t","RENAME next_t")){
            var sql=first+"ALTER TABLE t "+rename+";";
            var c=sdk.mergeAlter(sql,true);
            assertEquals("ALTER TABLE t ADD x INT, "+rename+";",c.candidateSql());
            var span=c.evidence().getLast().span();
            assertEquals(rename,sql.substring(span.start(),span.end()));
        }
        for(String sql:List.of(first+"ALTER TABLE t RENAME TO db.other",
                first+"ALTER TABLE t RENAME TO T",
                first+"ALTER TABLE t RENAME TO next_t; ALTER TABLE next_t ADD y INT",
                first+"ALTER TABLE t RENAME TO next_t, ADD y INT",
                "ALTER TABLE a.t ADD x INT; ALTER TABLE a.t RENAME TO b.t",
                "ALTER TABLE a.t ADD x INT; ALTER TABLE a.t RENAME TO new_name"))
            assertThrows(IllegalArgumentException.class,()->sdk.mergeAlter(sql,true),sql);
    }
    @Test void noPartialRewriteOrCrossTableMerge(){
        for(String tail:List.of("ALTER TABLE b ADD y INT","ALTER TABLE a ADD X INT","DROP TABLE a",
                "ALTER TABLE a ADD y INT AFTER x","ALTER TABLE a ADD y INT, ALGORITHM=COPY",
                "ALTER TABLE a RENAME TO b","ALTER TABLE a ADD y INT /* ignored? */"))
            assertThrows(IllegalArgumentException.class,()->sdk.mergeAlter("ALTER TABLE a ADD x INT;"+tail));
        assertThrows(IllegalArgumentException.class,()->sdk.mergeAlter("ALTER TABLE a ADD x INT"));
    }
}
