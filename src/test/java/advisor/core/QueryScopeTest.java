package advisor.core;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class QueryScopeTest {
    static QueryFacts facts(String sql){return ColumnResolver.resolve(SelectGuard.parse(sql),Map.of("a",Set.of("id","created_at"),"b",Set.of("id","bid"),"c",Set.of("id")));}
    static QueryFacts.Ref last(String sql){return facts(sql).refs().getLast();}
    @Test void collectPhysicalTablesNotDerivedAliasesOrColumnQualifiers(){
        var q=SelectGuard.parse("SELECT x.k FROM (SELECT t.k FROM (SELECT k FROM db.t) t) x JOIN u a ON a.k=x.k");
        assertEquals(Set.of("db.t","u"),q.physicalTables());
        var same=SelectGuard.parse("SELECT t.k FROM (SELECT t.k FROM (SELECT k FROM t) t) t");
        assertEquals(Set.of("t"),same.physicalTables());
        assertEquals("TABLE_NOT_DECLARED",new OrderedIndexProbe(0,"SELECT 1 FROM (SELECT 1 FROM t) t",AnalyzeOptions.DEFAULT)
                .review(List.of("CREATE TABLE u(k INT)")).reasonCode());
    }
    @Test void laterTableInvisible(){assertEquals("UNKNOWN",last("select 1 from a join b on a.id=c.id join c on 1=1").status().name());}
    @Test void precedingOperandVisible(){assertEquals("a",last("select 1 from a join b on a.id=b.id join c on c.id=a.id").owner().alias());}
    @Test void commaPrecedence(){assertNull(last("select 1 from a,b join c on c.id=a.id").owner());}
    @Test void correlated(){var r=last("select 1 from a o where exists(select 1 from b i where i.bid=o.id)");assertNotEquals(r.block(),r.owner().block());}
    @Test void shadowMissingColumn(){assertNull(last("select 1 from a o where exists(select 1 from b o where o.created_at=1)").owner());}
    @Test void selfJoin(){var rs=facts("select 1 from a x join a y on x.id=y.id").refs();assertNotEquals(rs.getFirst().owner(),rs.getLast().owner());}
    @Test void qualifiedNameWithDuplicateAliasDoesNotChooseFirstTable(){
        var r=last("select 1 from a x join b x on x.bid=x.id");
        assertEquals(QueryFacts.Status.AMBIGUOUS,r.status());assertNull(r.owner());
    }
    @Test void caseOnlyLocalAliasCannotFallThroughToExactOuterAlias(){
        var r=last("select 1 from a x where exists(select 1 from b X where x.created_at=1)");
        assertEquals(QueryFacts.Status.UNKNOWN,r.status());assertNull(r.owner());
    }
    @Test void siblingInvisible(){assertNull(last("select 1 from a where exists(select 1 from b i) and exists(select 1 from c where i.id=1)").owner());}
    @Test void secondEdgeCanStartAtEitherVisibleInstance(){
        for(String source:List.of("x","y"))
            assertEquals(source,last("select 1 from a x inner join b y on x.id=y.id inner join c z on z.id="+source+".id").owner().alias());
    }
}
