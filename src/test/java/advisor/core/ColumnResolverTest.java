package advisor.core;
import org.junit.jupiter.api.Test;
import static advisor.core.QueryScopeTest.*;
import static org.junit.jupiter.api.Assertions.*;
class ColumnResolverTest {
    String state(String from){return last("select 1 from "+from+" where id=1").status().name();}
    @Test void joinOutputs(){assertEquals("AMBIGUOUS",state("a join b on a.id=b.id"));assertEquals("MERGED",state("a join b using(id)"));assertEquals("MERGED",state("a natural join b"));assertEquals("UNKNOWN",state("a natural join missing"));}
    @Test void thirdTableRestoresAmbiguity(){assertEquals("AMBIGUOUS",state("a join b using(id) join c on 1=1"));}
    @Test void missingUsingOperandDoesNotBecomeBaseColumn(){
        assertNull(last("select 1 from a join c using(created_at) where created_at=1").owner());
    }
    @Test void confirmedMissingInnerColumnFallsBack(){
        var r=last("select 1 from a where exists(select 1 from b where created_at=1)");
        assertEquals("a",r.owner().alias());assertNotEquals(r.block(),r.owner().block());
    }
    @Test void qualifiedSide(){assertEquals("a",last("select 1 from a join b using(id) where a.id=1").owner().alias());}
    @Test void projectionBoundary(){var rs=facts("select YEAR(o.created_at) as id from a o where id=1 order by id").refs();assertEquals("o",rs.get(rs.size()-2).owner().alias());assertEquals("PROJECTION",rs.getLast().status().name());assertEquals("o",last("select YEAR(o.created_at) as id from a o order by o.id").owner().alias());}
    @Test void unknownInnerDoesNotFallBack(){assertNull(last("select 1 from a where exists(select 1 from missing where created_at=1)").owner());}
    @Test void derivedOpaque(){assertNull(last("select 1 from (select id from a) d where d.id=1").owner());}
    @Test void sourceOnlyRespectsJoinOrder(){
        var refs=ColumnResolver.inspectSources(SelectGuard.parseAutomaticSource(
            "select a.id from a a inner join b b on c.id=b.id inner join c c on b.id=c.id")).refs();
        assertTrue(refs.stream().anyMatch(r->r.node().toString().equals("c.id") && r.owner()==null));
        assertTrue(refs.stream().anyMatch(r->r.node().toString().equals("c.id") && r.owner()!=null));
    }
}
