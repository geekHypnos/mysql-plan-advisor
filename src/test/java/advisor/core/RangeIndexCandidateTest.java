package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class RangeIndexCandidateTest {
    final Map<String,Map<String,String>> types=Map.of("t",Map.of("a","int","b","int","label","varchar","d","date","body","text"));
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "a IN (NULL,42)|等值","a IN (1,NULL,2)|范围","label IN ('abc',NULL)|等值","a IN (NULL,NULL)|无"})
    void nullListMembersAreNotLookupKeys(String condition,String role){
        var sql="SELECT * FROM t WHERE "+condition;
        var q=SelectGuard.parseForIndexHints(sql,true).getFirst();
        var meta=new MetadataReader(types,Map.of("t",List.of()),List.of(),Map.of());
        var candidates=IndexAdvisor.suggest(ColumnResolver.resolve(q,meta.columns()),meta);
        if(role.equals("无"))assertTrue(candidates.isEmpty());
        else assertTrue(candidates.getFirst().reason().contains(role));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline(sql));
    }
    @ParameterizedTest @ValueSource(strings={"a NOT IN (1,NULL)","a BETWEEN NULL AND 3","a IN (1,NULL,'2')"})
    void nullAllowanceDoesNotGeneralizeOtherIndexShapes(String where){
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseForIndexHints("SELECT * FROM t WHERE "+where,true));
    }
    List<IndexCandidate> suggest(String clause,List<List<String>> keys,Set<String> nullable){
        var meta=new MetadataReader(types,Map.of("t",keys),List.of(),Map.of("t",nullable));
        var q=SelectGuard.parse("SELECT * FROM t WHERE "+clause);
        return IndexAdvisor.suggest(ColumnResolver.resolve(q,meta.columns()),meta);
    }
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "a IN (42)|a|等值","a IN (1,2)|a|范围","label IN ('aa','bb')|label|范围",
        "b BETWEEN 2 AND 7|b|范围","b NOT BETWEEN 1 AND 6|b|范围","d BETWEEN '2023-01-01' AND '2024-01-01'|d|范围",
        "b<=4|b|范围","4<=b|b|范围","b!=3|b|范围","3<>b|b|范围",
        "label LIKE 'ab_%'|label|范围","label LIKE '!_%' ESCAPE '!'|label|范围",
        "label LIKE '%%foo' ESCAPE '%'|label|范围","b IS NULL|b|等值","b IS NOT NULL|b|范围"})
    void classifiesAccessTerms(String condition,String col,String role){
        var candidate=suggest(condition,List.of(),Set.of("b")).getFirst();
        assertEquals(List.of(col),candidate.columns());assertTrue(candidate.reason().contains(role),candidate.reason());
    }
    @ParameterizedTest @ValueSource(strings={
        "label=123","123=label","label>=123","label IN (1,2)","label BETWEEN 1 AND 9",
        "a LIKE '1%'","d LIKE '2024%'","body LIKE 'ab%'","label LIKE '%abc'","label LIKE '_abc'",
        "label LIKE ''","label LIKE '!' ESCAPE '!'","b BETWEEN 5 AND 3","b NOT BETWEEN 5 AND 3",
        "a IN (1,2) OR label LIKE 'ab%'","a IS NULL","a IS NOT NULL"})
    void unsupportedOrMisleadingAccessTermsAreNotCandidates(String condition){
        assertTrue(suggest(condition,List.of(),Set.of("b")).isEmpty(),condition);
    }
    @Test void equalityThenOneUsableRangeAndPrefixSuppression(){
        String clause="a BETWEEN 0 AND 4 AND a=2 AND label LIKE 'abc%' AND b IN (1,2)";
        assertEquals(List.of("a","label"),suggest(clause,List.of(),Set.of()).getFirst().columns());
        assertTrue(suggest(clause,List.of(List.of("a","label","b")),Set.of()).isEmpty());
    }
    @Test void configuredKeyPartCapChangesTheProposedPrefixNotTheEvidence(){
        var q=SelectGuard.parse("SELECT * FROM t WHERE a=1 AND b=2 AND label='x' AND d>='2024-01-01'");
        var meta=new MetadataReader(types,Map.of("t",List.of()),List.of(),Map.of());
        var facts=ColumnResolver.resolve(q,meta.columns());
        assertEquals(List.of("a","b","label"),IndexAdvisor.suggest(facts,meta).getFirst().columns());
        for(int cap:List.of(1,2,4,16)){
            var options=new AnalyzeOptions(1000,10,10000,767,3072,cap);
            assertEquals(List.of("a","b","label","d").subList(0,Math.min(cap,4)),
                    IndexAdvisor.suggest(facts,meta,options).getFirst().columns());
        }
        assertTrue(IndexAdvisor.suggest(facts,meta,new AnalyzeOptions(1000,10,10000,767,3072,0)).isEmpty());
        for(int invalid:List.of(-1,17))assertThrows(IllegalArgumentException.class,()->new AnalyzeOptions(1000,10,10000,767,3072,invalid));
    }
    @Test void localAndCorrelatedBindingsStaySeparate(){
        var meta=new MetadataReader(types,Map.of("t",List.of()),List.of(),Map.of());
        var q=SelectGuard.parse("SELECT x.a FROM t x WHERE EXISTS(SELECT y.a FROM t y WHERE x.b BETWEEN 1 AND 2 AND y.label LIKE 'q%')");
        var candidates=IndexAdvisor.suggest(ColumnResolver.resolve(q,meta.columns()),meta);
        assertEquals(List.of(List.of("label")),candidates.stream().map(IndexCandidate::columns).toList());
    }
    @ParameterizedTest @ValueSource(strings={
        "SELECT * FROM t WHERE a IN (1,?)","SELECT * FROM t WHERE b BETWEEN ? AND ?"})
    void borrowedAndOwnedOnlinePathsRejectParametersBeforeJdbc(String sql){
        assertNotNull(SelectGuard.parse(sql));
        assertThrows(UnboundParameterException.class,()->new MysqlAdvisor().analyzeOwned(()->{throw new AssertionError("JDBC");},sql,AnalyzeOptions.DEFAULT));
    }
    @ParameterizedTest @ValueSource(strings={
        "a BETWEEN (SELECT 1) AND 9","a IN (1,sleep(1))","a IN (1,'2')","a BETWEEN 1 AND '9'",
        "a BETWEEN 1 AND 2 FOR UPDATE","a IS NULL; SELECT 2"})
    void neverTreatsUnvalidatedTextAsRange(String clause){
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline("SELECT * FROM t WHERE "+clause));
    }
}
