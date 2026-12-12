package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class OfflineIndexHintsTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    List<String> keys(String sql){return sdk.inspectIndexHints(sql).stream().map(h->h.table()+"."+h.column()).toList();}
    @ParameterizedTest @ValueSource(strings={"IS TRUE","IS FALSE","IS NOT TRUE","IS NOT FALSE"})
    void booleanTruthTestUsesOnlyBoundColumn(String op){
        String sql="SELECT * FROM a LEFT JOIN b ON b.active "+op;
        var hint=sdk.inspectIndexHints(sql).getFirst();
        assertEquals("b.active",hint.table()+"."+hint.column());
        assertEquals("join_truth_test",hint.evidence().getFirst().metric());
        assertTrue(keys("SELECT * FROM a,b WHERE active "+op).isEmpty());
        assertTrue(keys("SELECT * FROM a WHERE active "+op+" OR id=0").isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"'_abc'","'_'","''"})
    void patternWithoutLiteralPrefixIsOnlyAHeuristic(String pattern){
        var hint=sdk.inspectIndexHints("SELECT * FROM t WHERE name LIKE "+pattern).getFirst();
        assertEquals("where_like_heuristic",hint.evidence().getFirst().metric());
        assertTrue(hint.validation().contains("启发式"));
    }
    @Test void selfJoinRetainsTwoFixedSpellingsWithoutDuplicatingTheSourceSuggestion(){
        String sql="SELECT * FROM t x JOIN t y ON x.a=y.a WHERE y.a=7";
        var hints=sdk.inspectFixedNoEnvIndexHints(sql,false);
        assertEquals(1,hints.size());var h=hints.getFirst();
        assertEquals("ALTER TABLE `t` ADD INDEX `qa_a` (`a`)",h.previewWithPrefix("qa_"));
        assertEquals(Set.of("x","y"),Set.copyOf(h.fixedReferenceTargets()));
        assertEquals("ALTER TABLE `y` ADD INDEX `qa_a` (`a`)",h.fixedReferencePreview("y","qa_"));
        assertThrows(IllegalArgumentException.class,()->h.fixedReferencePreview("unrelated","qa_"));
        assertTrue(sdk.inspectIndexHints(sql).getFirst().fixedReferenceTargets().isEmpty());
    }
    @Test void nullTupleAndDescendingRangeUseFixedSyntaxOnlyOnExplicitRequest(){
        String prefix="SELECT * FROM biz.t WHERE ";
        for(String pred:List.of("a IN (1,NULL)","a BETWEEN 4 AND 1","a NOT BETWEEN 4 AND 1")){
            String sql=prefix+pred+" AND b>0";
            var fixed=sdk.inspectFixedNoEnvIndexHints(sql,false);
            assertEquals(List.of("a"),fixed.stream().map(OfflineIndexHint::column).toList(),sql);
            var e=fixed.getFirst().evidence().getFirst();assertEquals("a",sql.substring(e.span().start(),e.span().end()));
            assertTrue(fixed.getFirst().validation().contains("启发式"));
            assertTrue(keys(sql).contains("biz.t.b"));
        }
        assertTrue(keys(prefix+"a IN (NULL)").isEmpty());
        assertEquals(List.of("a","b"),sdk.inspectFixedNoEnvIndexHints(prefix+"a IN (NULL) AND b>0",false)
                .stream().map(OfflineIndexHint::column).toList());
    }
    @Test void singleColumnsAndOriginalSpansWithoutMetadata(){
        String sql="SELECT '🐱',id FROM sakila.film f WHERE f.length=? AND release_year>=2005 AND f.length=80 ORDER BY f.title";
        var hints=sdk.inspectIndexHints(sql);
        assertEquals(List.of("sakila.film.length","sakila.film.release_year","sakila.film.title"),keys(sql));
        assertEquals(List.of("f.length","f.length"),hints.getFirst().evidence().stream().map(e->sql.substring(e.span().start(),e.span().end())).toList());
        assertEquals("SCHEMA_UNVERIFIED",hints.getFirst().status());
        assertEquals("ALTER TABLE `sakila`.`film` ADD INDEX (`length`)",hints.getFirst().ddlPreview());
        assertFalse(hints.getFirst().validation().isBlank());
    }
    @Test void mysqlNullSafePredicateBindsBothSidesButNotAnAmbiguousReference(){
        assertEquals(List.of("a.id","b.id","b.k"),keys("SELECT * FROM a JOIN b ON a.id <=> b.id WHERE ? <=> b.k"));
        assertTrue(keys("SELECT * FROM a,b WHERE id <=> NULL").isEmpty());
        assertEquals(List.of("a.id"),keys("SELECT * FROM a WHERE NULL <=> id"));
    }
    @Test void joinUsesBothVisibleInstancesButNotAmbiguousOrMergedBareColumns(){
        assertEquals(List.of("a.id","b.id","b.state"),keys("SELECT * FROM a x JOIN b y ON x.id=y.id WHERE y.state='open' AND shared=?"));
        String sql="SELECT '🐱' FROM a JOIN b USING(id) WHERE id=2";
        assertEquals(List.of("a.id","b.id"),keys(sql));
        for(var h:sdk.inspectIndexHints(sql)){
            assertEquals(1,h.evidence().size());var e=h.evidence().getFirst();
            assertEquals("join_using",e.metric());assertEquals(sql.indexOf("(id)")+1,e.span().start());
        }
        assertTrue(keys("SELECT * FROM a NATURAL JOIN b WHERE id=2").isEmpty());
        assertTrue(keys("SELECT * FROM t x,t y WHERE x.id=x.id").isEmpty());
        assertTrue(keys("SELECT * FROM a x,b y JOIN c z ON x.id=z.id").isEmpty());
    }
    @Test void usingEvidenceStaysOnItsOperandAndRespectsJoinDirection(){
        assertEquals(List.of("b.id","b.tenant"),keys("SELECT * FROM a LEFT JOIN b USING(id,tenant)"));
        assertEquals(List.of("a.id"),keys("SELECT * FROM a RIGHT JOIN b USING(id)"));
        String chain="SELECT * FROM a JOIN b USING(id) JOIN c USING(id)";
        assertEquals(List.of("a.id","b.id","c.id"),keys(chain));
        assertEquals(chain.lastIndexOf("id"),sdk.inspectIndexHints(chain).getLast().evidence().getFirst().span().start());
        assertEquals(1,sdk.inspectIndexHints("SELECT * FROM t x JOIN t y USING(id)").getFirst().evidence().size());
        assertTrue(keys("SELECT * FROM t x JOIN u X USING(id)").isEmpty());
    }
    @Test void visibleBlockNotCorrelatedDerivedOrShadowed(){
        assertEquals(List.of("u.flag"),keys("SELECT * FROM t x WHERE EXISTS (SELECT id FROM u y WHERE y.flag=? AND code=1 AND y.id=x.id)"));
        assertEquals(List.of("u.flag"),keys("SELECT * FROM (SELECT id FROM u WHERE flag=1) d WHERE d.id=2"));
        assertTrue(keys("SELECT * FROM t x JOIN u X ON x.id=X.id").isEmpty());
        assertTrue(keys("SELECT YEAR(d) AS k FROM t GROUP BY k ORDER BY k").isEmpty());
    }
    @Test void mirrorsNoEnvRangeAndSuffixBoundaries(){
        assertEquals(List.of("t.a","t.b","t.k"),keys("SELECT k FROM t WHERE a IN (?) AND b BETWEEN 1 AND 9 AND c>2 GROUP BY k ORDER BY q"));
        assertEquals(List.of("t.k"),keys("SELECT k FROM t GROUP BY k"));
        assertTrue(keys("SELECT k FROM t ORDER BY k").isEmpty());
        assertEquals(List.of("t.tenant"),keys("SELECT k FROM t WHERE tenant=1 AND (b=1 OR b=2) ORDER BY k"));
        assertTrue(keys("SELECT * FROM t WHERE name LIKE '%z' OR id=?").isEmpty());
        assertEquals(List.of("t.name"),keys("SELECT * FROM t WHERE name LIKE 'ab%'"));
        assertTrue(keys("SELECT * FROM t WHERE id BETWEEN 9 AND 1").isEmpty());
    }
    @Test void sourceCasesDoNotTurnAggregateArgumentsOrMixedSortsIntoIndexes(){
        assertEquals(List.of("film.length","film.language_id","film.release_year"),keys(
                "SELECT release_year, sum(length) FROM film WHERE length = 123 AND language_id = 1 GROUP BY release_year;"));
        assertEquals(List.of("film.length"),keys("SELECT release_year, sum(length) FROM film WHERE length = 123 GROUP BY release_year,(length+language_id);"));
        assertEquals(List.of("film.length"),keys("SELECT * FROM film WHERE length = 123 ORDER BY release_year ASC, language_id DESC;"));
        assertTrue(keys("SELECT * FROM film HAVING title='abc'").isEmpty());
        assertTrue(keys("SELECT title FROM film WHERE ABS(language_id)=3 GROUP BY title").isEmpty());
        assertEquals(List.of("t.a"),keys("SELECT YEAR(d) AS k FROM t WHERE a=1 ORDER BY k,b"));
    }
    @Test void outerJoinConditionIsNotALookupOnItsPreservedSide(){
        String tail=" JOIN country b ON a.country_id=b.country_id";
        assertEquals(List.of("country.country_id"),keys("SELECT * FROM city a LEFT"+tail));
        assertEquals(List.of("city.country_id","country.code"),keys("SELECT * FROM city a RIGHT"+tail+" WHERE b.code=?"));
        assertEquals(List.of("country.country_id"),keys("SELECT * FROM city a LEFT JOIN country b ON a.country_id=b.country_id AND a.code=1"));
    }
    @Test void unionUsesIndependentAliasesAndOriginalStatementSpans(){
        String sql="SELECT '🐱' AS result FROM orders x WHERE x.ID=? UNION ALL SELECT 'k' FROM archive x WHERE x.id=1 "+
                "UNION DISTINCT SELECT 'last' FROM orders y WHERE y.id=2 ORDER BY result";
        var hints=sdk.inspectIndexHints(sql);
        assertEquals(List.of("orders.ID","archive.id"),keys(sql));
        assertEquals(List.of("x.ID","y.id"),hints.getFirst().evidence().stream()
                .map(e->sql.substring(e.span().start(),e.span().end())).toList());
        assertThrows(IllegalArgumentException.class,()->sdk.inspectIndexHints(sql+" FOR UPDATE"));
        assertThrows(IllegalArgumentException.class,()->sdk.inspectIndexHints("SELECT id FROM t WHERE a=? UNION SELECT a,b FROM u"));
    }
    @Test void straightJoinAndDateSortFromUpstreamCorpus(){
        assertEquals(List.of("country.country_id"),keys("SELECT a.country_id, a.last_update FROM city a STRAIGHT_JOIN country b ON a.country_id=b.country_id;"));
        assertTrue(keys("SELECT last_update FROM film ORDER BY DATE(last_update)").isEmpty());
        assertEquals(List.of("film.id"),keys("SELECT last_update FROM film WHERE id=1 ORDER BY DATE(last_update)"));
    }
    @Test void semijoinNeedsIndependentlyLocalOperands(){
        String sql="SELECT a.address FROM sakila.address a WHERE a.city_id IN (SELECT c.city_id FROM sakila.city c WHERE c.flag=1)";
        assertEquals(List.of("sakila.address.city_id","sakila.city.city_id","sakila.city.flag"),keys(sql));
        assertEquals(List.of("sakila.city.flag"),keys(sql.replace("SELECT c.city_id","SELECT a.city_id")));
        assertEquals(List.of("sakila.city.flag"),keys(sql.replace("SELECT c.city_id","SELECT city_id")));
        assertEquals(List.of("sakila.city.flag"),keys(sql.replace(" IN ("," NOT IN (")));
        assertThrows(IllegalArgumentException.class,()->sdk.inspectIndexHints(sql.replace("WHERE c.flag=1","LIMIT 1")));
    }
    @Test void formattedDateAndDistinctCountAreNotBaseKeys(){
        String sql="SELECT DATE_FORMAT(t.last_update,'%Y-%m-%d'), COUNT(DISTINCT (t.city)) FROM city t "+
                "WHERE t.last_update>'2018-10-22' AND t.city LIKE '%Chrome%' AND t.city='eip' "+
                "GROUP BY DATE_FORMAT(t.last_update,'%Y-%m-%d') ORDER BY DATE_FORMAT(t.last_update,'%Y-%m-%d')";
        assertEquals(List.of("city.last_update","city.city"),keys(sql));
        assertTrue(keys("SELECT COUNT(DISTINCT (t.city)) FROM city t").isEmpty());
    }
    @Test void modeDependentDoubleQuotedOperandIsOpaqueNotAnIndexColumnOrLiteral(){
        assertEquals(List.of("t.tenant"),keys("SELECT id FROM t WHERE tenant=? AND city=\"New York\" ORDER BY id"));
        assertTrue(keys("SELECT * FROM t WHERE \"id\"=?").isEmpty());
        assertTrue(keys("SELECT * FROM t WHERE name=\"id\"").isEmpty());
        String sql="SELECT city FROM(SELECT city_id FROM city WHERE city=\"A Corua (La Corua)\" ORDER BY last_update DESC LIMIT 50,10) I "+
                "JOIN city ON (I.city_id=city.city_id) JOIN country ON (country.country_id=city.country_id) ORDER BY city DESC";
        assertEquals(List.of("country.country_id","city.country_id"),keys(sql));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline("SELECT id FROM t WHERE city=\"New York\""));
    }
    @Test void syntaxOwnershipDoesNotLeakIntoBoundCandidatesOrExecution(){
        var sql="SELECT * FROM t WHERE id=?";
        var q=SelectGuard.parse(sql);
        assertTrue(ColumnResolver.resolve(q,Map.of()).refs().stream().noneMatch(r->r.status()==QueryFacts.Status.SOURCE_ONLY || r.status()==QueryFacts.Status.BOUND));
        assertFalse(sdk.inspectIndexHints(sql).isEmpty());
        assertTrue(sdk.analyzeExplain(sql,"{\"query_block\":{\"table\":{\"table_name\":\"t\"}}}").indexCandidates().isEmpty());
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline("SELECT sum(length) FROM film GROUP BY title"));
        assertThrows(UnboundParameterException.class,()->SelectGuard.parseOnline(sql));
    }
    @ParameterizedTest @ValueSource(strings={"INSERT INTO t VALUES(1)","SELECT * FROM t; SELECT * FROM u",
            "SELECT * FROM t WHERE id=? FOR UPDATE","SELECT * FROM t WHERE RAND()>0"})
    void rejectsOutsideOfflineSelectEnvelope(String sql){
        assertThrows(IllegalArgumentException.class,()->sdk.inspectIndexHints(sql));
    }
}
