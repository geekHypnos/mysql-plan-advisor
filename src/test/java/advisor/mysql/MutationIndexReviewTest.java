package advisor.mysql;

import advisor.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class MutationIndexReviewTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final BorrowedConnectionTest.Fake f=new BorrowedConnectionTest.Fake();
    MutationIndexReviewTest(){
        f.columnRows=new ArrayList<>();
        for(String n:List.of("id","tenant","payload","created"))
            f.columnRows.add(new String[]{n,n.equals("payload")?"varchar":"int","YES",null,null,null,null,null,null});
    }
    AnalysisReport review(String sql){return sdk.reviewMutationIndexes(f.connection(),sql,AnalyzeOptions.DEFAULT);}
    List<String> targets(String sql){return review(sql).indexCandidates().stream().map(c->c.table()+":"+String.join(",",c.columns())).toList();}
    @ParameterizedTest @ValueSource(strings={"IS TRUE","IS FALSE","IS NOT TRUE","IS NOT FALSE"})
    void booleanTruthTestUsesOnlyBoundColumn(String op){
        assertEquals(List.of("t:tenant"),targets("DELETE FROM t WHERE tenant "+op));
        assertTrue(targets("DELETE FROM t WHERE payload "+op).isEmpty());
        assertTrue(f.queries.stream().noneMatch(q->q.startsWith("DELETE ") || q.startsWith("EXPLAIN")));
    }
    @Test void returnsTypedCompositeAndSuppressesExistingPrefixWithoutExecutingTheWrite(){
        String sql="UPDATE fixture.t SET payload='?' WHERE tenant=1 AND created>=2";
        assertEquals(List.of("fixture.t:tenant,created"),targets(sql));
        assertEquals(3,f.queries.size());assertEquals("SHOW CREATE TABLE `fixture`.`t`",f.queries.getFirst());
        assertTrue(f.queries.stream().skip(1).allMatch(s->s.startsWith("SELECT") && s.contains("information_schema.")));
        f.indexRows=List.of(new String[]{"ix","tenant",null,"A"},new String[]{"ix","created",null,"D"});
        assertTrue(targets(sql).isEmpty());assertEquals(0,f.closed);
        assertTrue(targets("DELETE FROM t WHERE payload=2").isEmpty(),"varchar vs numeric lookup");
    }
    @Test void mysqlNullSafeEqualityUsesBoundTypesAndNullabilityWithoutExecuting(){
        assertEquals(List.of("t:tenant,created"),targets("DELETE FROM t WHERE created>1 AND 7 <=> tenant"));
        assertEquals(List.of("t:tenant"),targets("DELETE FROM t WHERE tenant <=> NULL"));
        assertTrue(targets("DELETE FROM t WHERE payload <=> 3").isEmpty());
        f.columnRows.get(1)[2]="NO";
        assertTrue(targets("DELETE FROM t WHERE NULL <=> tenant").isEmpty());
        assertTrue(f.queries.stream().noneMatch(q->q.startsWith("DELETE ") || q.startsWith("EXPLAIN")));
    }
    @Test void usingDeleteAndUnionBranchesOnlyReadOneDictionaryPerSource(){
        assertEquals(List.of("old:id","orders:tenant"),targets("DELETE FROM x USING orders x LEFT JOIN old y USING(id) WHERE x.tenant=1"));
        for(String verb:List.of("INSERT","REPLACE")){
            f.queries.clear();
            String sql=verb+" INTO archive (id) SELECT id FROM src s WHERE s.id=1 UNION ALL SELECT id FROM src s WHERE s.tenant=2";
            assertEquals(List.of("src:id","src:tenant"),targets(sql));assertEquals(3,f.queries.size());
            assertTrue(f.queries.stream().noneMatch(q->q.contains("archive")));
        }
    }
    @Test void fullStatementLimitAndDedupAreNotPerUnionArm(){
        String base="SELECT id FROM %s WHERE id=%d";
        var parts=new ArrayList<String>();
        for(String table:List.of("z","a","b","a","c"))parts.add(base.formatted(table,parts.size()));
        assertEquals(List.of("a:id","b:id","c:id"),targets("INSERT INTO sink(id) "+String.join(" UNION ALL ",parts)));
        assertEquals(12,f.queries.size());
    }
    @Test void membershipUsesBothLocalKeysAndChecksTypes(){
        String head="INSERT INTO dst SELECT x.id FROM t x WHERE x.id IN (SELECT y.";
        assertEquals(List.of("t:id","u:id,tenant"),targets(head+"id FROM u y WHERE y.tenant=1)"));
        assertEquals(List.of("t:id","u:tenant"),targets(head+"payload FROM u y WHERE y.tenant=1)"));
        assertEquals(List.of("u:tenant"),targets((head+"id FROM u y WHERE y.tenant=1)").replace("SELECT y.id","SELECT x.id")));
    }
    @Test void missingDictionaryIsNotAnEmptyIndexList(){
        f.tableDefinition="CREATE TEMPORARY TABLE t (id int)";
        var r=review("DELETE FROM t WHERE id=1");
        assertTrue(r.indexCandidates().isEmpty());assertFalse(r.warnings().isEmpty());assertEquals(1,f.queries.size());
        f.tableDefinition="CREATE TABLE t(id int)";f.deniedIndexTable="t";
        r=review("UPDATE t SET payload='x' WHERE id=1");
        assertTrue(r.indexCandidates().isEmpty());assertFalse(r.warnings().isEmpty());assertEquals(0,f.closed);
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE t SET payload=? WHERE id=1","INSERT INTO t VALUES(?)","DELETE FROM t WHERE id=?",
        "UPDATE t SET payload=1; DELETE FROM u","INSERT INTO t SELECT id FROM src FOR UPDATE","SELECT id FROM t","UPDATE IGNORE t SET payload=1",
        "DELETE FROM t WHERE id=\"column_or_string\""})
    void rejectsBeforeAnyJdbc(String sql){
        if(sql.contains("?"))assertThrows(UnboundParameterException.class,()->review(sql));
        else assertThrows(IllegalArgumentException.class,()->review(sql));
        assertEquals(0,f.calls);
    }
    @Test void upstreamWritesWithSyntheticTypesDoNotTurnAssignmentsIntoLookupColumns(){
        f.columnRows.clear();
        for(String name:List.of("city_id","country_id","city","last_update","country","length","language_id"))
            f.columnRows.add(new String[]{name,"int","NO",null,null,null,null,null,null});
        // Fixed common/cases.go L147, L154, L157; dictionary is deliberately synthetic, not Sakila.
        var joined=List.of("city:country_id,city_id","country:country_id");
        assertEquals(joined,targets("DELETE city, country FROM city INNER JOIN country using (country_id) WHERE city.city_id = 1;"));
        assertEquals(joined,targets("UPDATE city INNER JOIN country USING(country_id) SET city.city = 'Abha', city.last_update = '2006-02-15 04:45:25', country.country = 'Afghanistan' WHERE city.city_id=10;"));
        assertEquals(List.of("film:language_id"),targets("UPDATE film SET length = 10 WHERE language_id = 20;"));
    }
    @Test void dummyTableIsNotASessionObjectToLookup(){
        assertTrue(review("INSERT INTO city (country_id) SELECT 10 FROM DUAL;").warnings().isEmpty());
        assertEquals(0,f.calls);
    }
    @Test void valuesHaveNoReadSource(){
        assertTrue(targets("INSERT INTO t(id) VALUES(1),(2)").isEmpty());assertEquals(0,f.calls);
    }
}
