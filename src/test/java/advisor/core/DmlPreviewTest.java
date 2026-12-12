package advisor.core;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DmlPreviewTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void keepsPredicateOrderingLimitNotAssignments(){
        String sql="UPDATE orders o SET label='🐱WHERE' WHERE o.id >= 2 ORDER BY o.id DESC LIMIT 4";
        var c=sdk.previewDml(sql);
        assertEquals("SELECT * FROM orders o WHERE o.id >= 2 ORDER BY o.id DESC LIMIT 4",c.candidateSql());
        assertEquals("ACCESS_PREVIEW_ONLY",c.status());
        assertTrue(c.evidence().stream().anyMatch(e->e.value().equals("o.id >= 2") &&
            e.value().equals(sql.substring(e.span().start(),e.span().end()))));
        assertEquals("SELECT * FROM orders WHERE id = 1 LIMIT 1",sdk.previewDml("DELETE FROM orders WHERE id = 1 LIMIT 1").candidateSql());
    }
    @Test void extractsOnlyInsertSelectSource(){
        var c=sdk.previewDml("INSERT INTO dest(id) SELECT id FROM src WHERE id>1");
        assertEquals("SELECT id FROM src WHERE id>1",c.candidateSql());
        var v=sdk.previewDml("INSERT INTO dest(id) VALUES(1),(2)");
        assertEquals("SELECT 1 FROM DUAL",v.candidateSql());assertTrue(v.preconditions().stream().anyMatch(s->s.contains("占位")));
    }
    @Test void joinedWritesPreserveOnlyTheReadScope(){
        String read="city a LEFT JOIN country b ON a.id=b.id";
        String update="UPDATE "+read+" SET a.v='🐱 WHERE SET', b.v=a.v WHERE (a.k=1 OR b.id IS NULL);";
        var r=sdk.previewDml(update);
        assertEquals("SELECT * FROM "+read+" WHERE (a.k=1 OR b.id IS NULL)",r.candidateSql());
        assertEquals("ACCESS_PREVIEW_ONLY",r.status());
        assertTrue(r.evidence().stream().anyMatch(e->e.value().equals(read)));
        for(var e:r.evidence())assertEquals(e.value(),update.substring(e.span().start(),e.span().end()));
        assertEquals("SELECT * FROM "+read+" WHERE b.id IS NULL",sdk.previewDml("DELETE a,b FROM "+read+" WHERE b.id IS NULL").candidateSql());
        assertEquals("SELECT * FROM t a,u b WHERE a.id=b.id",
                sdk.previewDml("UPDATE t a,u b SET a.k=1,b.k=NULL WHERE a.id=b.id").candidateSql());
        assertEquals("SELECT * FROM t a JOIN u b USING(id)",sdk.previewDml("DELETE b FROM t a JOIN u b USING(id)").candidateSql());
    }
    @Test void fixedSpellingChangesOnlyAstJoinModifiersAndTheBareDummySource(){
        String from="city a INNER   JOIN country b ON a.id=b.id LEFT JOIN c ON b.id=c.id";
        String sql="DELETE a FROM "+from+" WHERE a.note='INNER JOIN'";
        var preview=sdk.previewDml(sql);
        assertEquals("SELECT * FROM city a JOIN country b ON a.id=b.id LEFT JOIN c ON b.id=c.id WHERE a.note='INNER JOIN'",preview.candidateSql());
        for(var e:preview.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
        assertEquals("SELECT 'DUAL' FROM dual",sdk.previewDml("INSERT INTO d SELECT 'DUAL' FROM DUAL").candidateSql());
        assertEquals("SELECT k FROM app.DUAL",sdk.previewDml("INSERT INTO d SELECT k FROM app.DUAL").candidateSql());
    }
    @Test void joinedPreviewRefusesUnprovedAssignmentReadsOrWriteModifiers(){
        for(String sql:List.of("UPDATE t a JOIN u b USING(id) SET a.v=(SELECT x FROM w)",
                "UPDATE t a JOIN u b USING(id) SET v=1","UPDATE IGNORE t a JOIN u b USING(id) SET a.v=1",
                "DELETE t FROM t a JOIN u b USING(id)","DELETE a,a FROM t a JOIN u b USING(id)",
                "UPDATE t a JOIN u b USING(id) SET a.v=RAND()","DELETE a FROM t a JOIN u b USING(id) LIMIT 1",
                "UPDATE t a JOIN u a USING(id) SET a.v=3","DELETE LOW_PRIORITY a FROM t a JOIN u b USING(id)"))
            assertThrows(IllegalArgumentException.class,()->sdk.previewDml(sql),sql);
    }
    @Test void targetListUsingSyntaxSharesDispatcherAndOriginalOffsets(){
        String sql="DELETE FROM l, r USING lhs AS l JOIN rhs r USING(id) WHERE l.note='🐱 USING'";
        String expected="SELECT * FROM lhs AS l JOIN rhs r USING(id) WHERE l.note='🐱 USING'";
        var p=sdk.previewDml(sql);assertEquals(expected,p.candidateSql());
        for(var e:p.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
        var result=sdk.rewriteStatement(sql,java.util.Set.of(StatementRewriteSequence.Rule.DML_TO_SELECT)).outcome().orElseThrow();
        assertEquals(expected,result.sql());assertEquals("ACCESS_PREVIEW_ONLY",result.status());
        for(String invalid:List.of(sql+" LIMIT 1",sql+";SELECT 1",sql+" FOR UPDATE",sql.replace("l, r","r, r"),
                sql.replace("lhs AS l","(SELECT id FROM lhs) l"),sql.replace("FROM l,","FROM lhs,")))
            assertThrows(IllegalArgumentException.class,()->sdk.previewDml(invalid));
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,sql));
    }
    @Test void rejectsAmbiguousOrUnsafePreviews(){
        for(String sql:List.of("UPDATE a JOIN b ON a.id=b.id SET ghost.v=1","DELETE ghost FROM a JOIN b ON a.id=b.id",
            "DELETE FROM ghost USING a,b WHERE a.id=b.id","UPDATE t SET v=1; SELECT 1","DELETE FROM t WHERE unknown_function(id)=1",
            "UPDATE t SET v=1 /*! WHERE id=1 */","DROP TABLE t"))
            assertThrows(IllegalArgumentException.class,()->sdk.previewDml(sql),sql);
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,"DELETE FROM orders WHERE id=1"));
    }
}
