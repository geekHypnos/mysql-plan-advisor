package advisor.core;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
class SqlRulesTest {
    static final String PLAN="{\"query_block\":{\"message\":\"No tables used\"}}";
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "where YEAR(id)=2025|NON_SARGABLE_PREDICATE","where id=YEAR(2025)|none",
        "where id like '%hi'|LEADING_WILDCARD_LIKE","where id like '_hi'|LEADING_WILDCARD_LIKE",
        "where id like 'hi%'|none","where id like '!%hi' escape '!'|none",
        "limit 1 offset 10000|LARGE_OFFSET_PAGINATION","limit 9999,1|none","limit 10000,1|LARGE_OFFSET_PAGINATION"})
    void sqlPatterns(String tail,String code){
        String sql="select * from a "+tail;
        var f=new MysqlAdvisor().analyzeExplain(sql,PLAN).findings();
        if(code.equals("none"))assertTrue(f.isEmpty()); else{
            assertEquals(1,f.size());assertEquals(code,f.getFirst().code());
            var span=f.getFirst().evidence().getFirst().span();assertNotNull(span);
            assertTrue(span.end()>span.start() && span.end()<=sql.length());
        }
    }
    @Test void correlatedPredicateUsesOuterColumnBinding(){
        var q=SelectGuard.parse("select 1 from a o where exists(select 1 from b i where year(o.id)=1)");
        var facts=ColumnResolver.resolve(q,java.util.Map.of("a",java.util.Set.of("id"),"b",java.util.Set.of("id")));
        var exists=facts.predicates().stream().filter(p->p.expression() instanceof net.sf.jsqlparser.expression.operators.relational.ExistsExpression).findFirst().orElseThrow();
        var predicate=facts.predicates().stream().filter(p->p.expression() instanceof net.sf.jsqlparser.expression.operators.relational.EqualsTo).findFirst().orElseThrow();
        assertNotEquals(exists.block(),predicate.block());
        var column=((net.sf.jsqlparser.expression.Function)((net.sf.jsqlparser.expression.BinaryExpression)predicate.expression()).getLeftExpression()).getParameters().getFirst();
        var ref=facts.refs().stream().filter(r->r.node()==column).findFirst().orElseThrow();
        assertEquals(predicate.block(),ref.block());assertNotEquals(ref.block(),ref.owner().block());
        assertEquals(exists.block(),ref.owner().block());assertEquals("a",ref.owner().table());
    }
    @Test void nestedHitsHaveSeparateLocations(){
        var f=new MysqlAdvisor().analyzeExplain("select * from a where year(id)=1 and exists(select 1 from b where year(id)=1)",PLAN).findings();
        assertEquals(2,f.size());assertNotEquals(f.getFirst().evidence(),f.getLast().evidence());
        assertNotEquals(f.getFirst().evidence().getLast().value(),f.getLast().evidence().getLast().value());
    }
}
