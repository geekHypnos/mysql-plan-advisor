package advisor.core;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class CheckedRowQueryTest {
    @Test void persistentCatalogMustBoundAllTouchedColumnsAndResolveTheExactTable(){
        var q=CheckedRowQuery.parse("SELECT label FROM t WHERE flag=2");
        assertTrue(q.definition("CREATE TABLE `t` (`label` varchar(64),`flag` int unsigned) ENGINE=InnoDB"));
        for(String ddl:List.of("CREATE TEMPORARY TABLE t(label VARCHAR(20),flag INT) ENGINE=InnoDB",
                "CREATE TABLE t(label LONGTEXT,flag INT) ENGINE=InnoDB","CREATE TABLE wrong(label VARCHAR(8),flag INT) ENGINE=InnoDB",
                "CREATE TABLE t(label VARCHAR(8),flag INT) ENGINE=MEMORY","CREATE TABLE t(label VARCHAR(65),flag INT) ENGINE=InnoDB",
                "CREATE TABLE t(label VARCHAR(8),flag INT AS (1)) ENGINE=InnoDB","CREATE TABLE t(label VARCHAR(8)) ENGINE=InnoDB"))
            assertFalse(q.definition(ddl),ddl);
    }
    @Test void admitsDeterministicBagsButNotOtherExecutionContracts(){
        for(String sql:List.of("SELECT a,b FROM t WHERE id=1 OR id=2","SELECT a AS label FROM t WHERE id IN (1,2)","SELECT a FROM t"))
            assertEquals("t",CheckedRowQuery.parse(sql).table());
        for(String sql:List.of("SELECT a FROM t ORDER BY a","SELECT a FROM t LIMIT 1","SELECT a FROM db.t","SELECT a FROM t WHERE id=?",
                "SELECT a FROM t FOR UPDATE","SELECT a FROM t WHERE EXISTS(SELECT id FROM u)","SELECT a FROM t; SELECT b FROM t","SELECT SLEEP(0) FROM t",
                "SELECT a FROM t WHERE id=1 /*!50000 OR 1=1 */","SELECT a INTO OUTFILE 'x' FROM t","SELECT a FROM t JOIN u ON t.id=u.id"))
            assertThrows(IllegalArgumentException.class,()->CheckedRowQuery.parse(sql),sql);
    }
}
