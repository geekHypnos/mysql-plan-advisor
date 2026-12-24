package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class MutationIndexHintsTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    List<String> keys(String sql){return sdk.inspectMutationIndexHints(sql).stream().map(h->h.table()+"."+h.column()).toList();}
    @Test void readsOriginalWhereAndOrderNeverSetOrItsLiteral(){
        String sql="UPDATE orders o SET o.note='🐱 o.tenant', o.payload=? WHERE o.tenant=? ORDER BY o.id LIMIT 1";
        var hints=sdk.inspectMutationIndexHints(sql);
        assertEquals(List.of("orders.tenant","orders.id"),keys(sql));
        var e=hints.getFirst().evidence().getFirst();
        assertEquals(sql.lastIndexOf("o.tenant"),e.span().start());
        assertEquals("o.tenant",sql.substring(e.span().start(),e.span().end()));
        assertEquals("SCHEMA_UNVERIFIED",hints.getFirst().status());
        assertTrue(keys("UPDATE orders SET payload=tenant").isEmpty());
    }
    @Test void joinLookupSideAndDeleteTargetUsingSpellingKeepSourceLocations(){
        String sql="DELETE FROM a,b USING orders a LEFT JOIN archived b ON a.id=b.order_id WHERE a.tenant=?";
        assertEquals(List.of("archived.order_id","orders.tenant"),keys(sql));
        for(var h:sdk.inspectMutationIndexHints(sql))for(var e:h.evidence()){
            assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));assertTrue(e.span().start()>sql.indexOf("USING"));
        }
        assertEquals(List.of("a.id","b.id","a.flag"),keys("UPDATE a JOIN b ON a.id=b.id SET b.note=a.note WHERE a.flag=1"));
    }
    @Test void usingKeyInWritePointsAtTheJoinNotTheTargetOrFilter(){
        String sql="DELETE FROM x USING a x LEFT JOIN b y USING(id) WHERE id=?";
        assertEquals(List.of("b.id"),keys(sql));
        var e=sdk.inspectMutationIndexHints(sql).getFirst().evidence().getFirst();
        assertEquals(sql.indexOf("(id)")+1,e.span().start());assertEquals("join_using",e.metric());
    }
    @Test void insertAndReplaceOnlyIndexTheReadSourceNotTheDestination(){
        for(String verb:List.of("INSERT","REPLACE")){
            String sql=verb+" INTO archive (id,note) SELECT id,'🐱 id' FROM orders WHERE id=? UNION ALL SELECT id,note FROM legacy WHERE tenant=?";
            assertEquals(List.of("orders.id","legacy.tenant"),keys(sql));
            var e=sdk.inspectMutationIndexHints(sql).getFirst().evidence().getFirst();
            assertEquals(sql.indexOf("id=?"),e.span().start());
            assertTrue(keys(verb+" INTO archive (id,note) VALUES (?, 'tenant'),(2,NULL)").isEmpty());
        }
        assertEquals(List.of("src.k"),keys("INSERT INTO dest(k) SELECT COUNT(*) FROM src WHERE k=?"));
    }
    @ParameterizedTest @ValueSource(strings={"SELECT * FROM t WHERE id=?","CREATE TABLE t(id int)",
        "UPDATE t SET a=1; DELETE FROM u","UPDATE IGNORE t SET a=1 WHERE id=2",
        "UPDATE t SET n=(SELECT n FROM u WHERE id=2) WHERE id=1",
        "DELETE z FROM a JOIN b ON a.id=b.id", "DELETE t FROM t JOIN t AS t ON t.id=t.id",
        "INSERT INTO t VALUES (1),(2,3)", "INSERT INTO t(k) VALUES(1,2)",
        "INSERT IGNORE INTO t(k) SELECT id FROM u", "INSERT INTO t(k) SELECT id FROM u FOR UPDATE",
        "REPLACE INTO t(k) SELECT id FROM u; SELECT 1","INSERT INTO t(k) VALUES (1) ON DUPLICATE KEY UPDATE k=2",
        "UPDATE t /*+ hint */ SET a=1 WHERE id=1"})
    void refusesUnsupportedOrIncompleteWriteEnvelopes(String sql){
        assertThrows(IllegalArgumentException.class,()->sdk.inspectMutationIndexHints(sql));
    }
    @Test void noPhysicalKeyFromWriteValues(){
        assertTrue(keys("UPDATE t SET a=b,b=1").isEmpty());
        assertEquals(List.of("u.b"),keys("REPLACE INTO t(a) SELECT x.a FROM u x WHERE x.b=3"));
    }
}
