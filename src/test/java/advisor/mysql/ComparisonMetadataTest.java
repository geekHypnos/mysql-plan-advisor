package advisor.mysql;

import advisor.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonMetadataTest {
    final BorrowedConnectionTest.Fake f=new BorrowedConnectionTest.Fake();
    static String[] col(String name,String type,String charset,String collation){
        return new String[]{name,type,"YES","10","40",null,null,null,null,null,charset,collation};
    }
    void columns(String type,String cs,String co,String other,String cs2,String co2){
        f.columnRows=List.of(col("key_a",type,cs,co),col("key_b",other,cs2,co2),col("id","int",null,null));
    }
    AnalysisReport run(String sql)throws Exception{
        f.expectedSql=sql;
        return new MysqlAdvisor().analyze(f.connection(),sql,AnalyzeOptions.DEFAULT);
    }
    List<Finding> conversion(AnalysisReport r){return r.findings().stream().filter(h->"ARG.003".equals(h.code())).toList();}
    static final String JOIN="SELECT * FROM t x JOIN t y ON x.KEY_A=y.key_b";
    @Test void eachJoinOperandCarriesItsOwnSpanAndSourceMetadata()throws Exception{
        columns("varchar","utf8mb4","utf8mb4_bin","bigint",null,null);
        var r=run(JOIN);var hits=conversion(r);assertEquals(1,hits.size());
        var e=hits.getFirst().evidence();
        for(var kv:Map.of("leftType",List.of("x.KEY_A","varchar"),"rightType",List.of("y.key_b","bigint")).entrySet()){
            var actual=e.stream().filter(v->v.metric().equals(kv.getKey())).findFirst().orElseThrow();
            assertEquals(kv.getValue().get(0),JOIN.substring(actual.span().start(),actual.span().end()));
            assertEquals(kv.getValue().get(1),actual.value());
        }
        assertTrue(r.rewriteCandidates().isEmpty());
        assertTrue(r.indexCandidates().stream().noneMatch(c->c.columns().contains("key_a")));
        assertEquals(4,f.queries.size());assertEquals(0,f.closed);
    }
    @Test void charsetAndCollationEvidenceDoesNotInventACoercionDirection()throws Exception{
        for(String cs:List.of("latin1","utf8mb4")){
            String co=cs.equals("latin1")?"latin1_bin":"utf8mb4_bin";
            columns("varchar","utf8mb4","utf8mb4_general_ci","varchar",cs,co);
            var r=run(JOIN+" WHERE x.id=2");var hits=conversion(r);assertEquals(1,hits.size());
            var ev=hits.getFirst().evidence();
            assertTrue(ev.stream().anyMatch(e->e.metric().equals("rightCollation") && e.value().equals(co)));
            assertEquals(cs.equals("latin1"),ev.stream().anyMatch(e->e.metric().equals("rightCharset") && e.value().equals(cs)));
            assertEquals(List.of(List.of("id")),r.indexCandidates().stream().map(IndexCandidate::columns).toList());
        }
    }
    @Test void usingComparisonResolvesTwoDefinitionsAtOneWrittenToken()throws Exception{
        String sql="SELECT * FROM t x LEFT JOIN u y USING (key_a)";
        f.columnsByTable=Map.of("t",Collections.singletonList(col("key_a","varchar","utf8mb4","utf8mb4_bin")),
                                "u",Collections.singletonList(col("key_a","bigint",null,null)));
        var sdk=new MysqlAdvisor();
        for(var report:List.of(run(sql),sdk.reviewComparisons(f.connection(),sql),sdk.reviewQueryIndexes(f.connection(),sql,AnalyzeOptions.DEFAULT))){
            var mismatch=conversion(report);assertEquals(1,mismatch.size());
            var ev=mismatch.getFirst().evidence();
            for(String side:List.of("leftType","rightType")){
                var e=ev.stream().filter(x->x.metric().equals(side)).findFirst().orElseThrow();
                assertEquals(side.equals("leftType")?"varchar":"bigint",e.value());assertEquals(sql.indexOf("key_a"),e.span().start());
                assertEquals("key_a",sql.substring(e.span().start(),e.span().end()));
            }
        }
        String chained=sql+" JOIN t z USING(key_a)";
        assertEquals(1,conversion(sdk.reviewComparisons(f.connection(),chained)).size(),"a merged left operand has no unique base-table owner");
        f.columnsByTable=Map.of("t",Collections.singletonList(col("key_a","int",null,null)),"u",Collections.singletonList(col("key_a","int",null,null)));
        assertTrue(conversion(sdk.reviewComparisons(f.connection(),sql)).isEmpty());
    }
    @Test void ordinaryTextKeyIsFixedUnderItsOwnKnownCollationNotByNumericCoercion()throws Exception{
        columns("varchar","utf8mb4","utf8mb4_general_ci","varchar",null,null);
        assertTrue(run("SELECT key_a FROM t WHERE key_a='a' ORDER BY key_a").findings().stream().anyMatch(h->h.code().equals("CLA.005")));
        for(String p:List.of("key_a=1","key_b='a'")){
            String key=p.substring(0,5);
            assertTrue(run("SELECT "+key+" FROM t WHERE "+p+" ORDER BY "+key).findings().stream().noneMatch(h->h.code().equals("CLA.005")));
        }
    }
    @Test void ineligibleSortStillHasDiagnosticEvidenceAtOriginalKey()throws Exception{
        columns("varchar","utf8mb4","utf8mb4_general_ci","int",null,null);
        String sql="SELECT * FROM t WHERE id=1 ORDER BY id DESC,key_b ASC";
        var r=run(sql);
        assertEquals(List.of("id"),r.indexCandidates().getFirst().columns());
        var evidence=r.findings().stream().filter(h->h.code().equals("CLA.005")).findFirst().orElseThrow().evidence();
        assertTrue(evidence.stream().anyMatch(e->e.metric().equals("fixed_key") && e.span().start()==sql.lastIndexOf("id")));
    }
    @Test void sameDefinitionOrMissingEvidenceNeverBecomesAMismatch()throws Exception{
        for(String coll:Arrays.asList("utf8mb4_bin",null)){
            columns("varchar","utf8mb4",coll,"varchar",coll==null?null:"utf8mb4","utf8mb4_bin");
            assertTrue(conversion(run(JOIN)).isEmpty());
        }
        columns(null,null,null,"bigint",null,null);
        assertTrue(conversion(run(JOIN)).isEmpty());
        columns("varchar","utf8mb4","utf8mb4_bin","int",null,null);
        for(String sql:List.of("SELECT * FROM t x JOIN t y ON key_a=y.id",
                "SELECT * FROM t x JOIN t y USING (key_a) WHERE key_a=x.id",
                "SELECT * FROM t x JOIN t y ON x.id=x.id WHERE x.key_a='1'"))
            assertTrue(conversion(run(sql)).isEmpty(),sql);
        f.tableDefinition="CREATE TEMPORARY TABLE t(id int)";
        assertTrue(conversion(run(JOIN)).isEmpty());
        assertTrue(conversion(new MysqlAdvisor().analyzeExplain(JOIN,f.plan)).isEmpty());
    }
    @Test void metadataOnlyReviewCanRunWhenExplainWouldFail()throws Exception{
        var sdk=new MysqlAdvisor();
        columns("varchar","utf8mb4","utf8mb4_general_ci","varchar","utf8mb4","utf8mb4_unicode_ci");
        f.queryFails=true;
        var r=sdk.reviewComparisons(f.connection(),JOIN);
        assertEquals(1,conversion(r).size());assertTrue(r.indexCandidates().isEmpty());assertTrue(r.rewriteCandidates().isEmpty());
        assertEquals(2,f.queries.size());assertEquals("SHOW CREATE TABLE `t`",f.queries.getFirst());
        String query=f.queries.getLast();
        assertTrue(query.contains("character_set_name,collation_name"));assertFalse(query.contains("statistics"));
        assertFalse(query.contains("character_maximum_length"));assertEquals(0,f.closed);
        f.metadataFails=true;
        r=sdk.reviewComparisons(f.connection(),JOIN);
        assertTrue(r.findings().isEmpty());assertFalse(r.warnings().isEmpty());
        int calls=f.calls;
        for(String invalid:List.of("UPDATE t SET id=3",JOIN+" WHERE x.id=?",JOIN+"; SELECT 1"))
            assertThrows(IllegalArgumentException.class,()->sdk.reviewComparisons(f.connection(),invalid));
        assertEquals(calls,f.calls);
    }
    @Test void upstreamIndexAdvisorFixturesIncludingMixedListAndBitAreNotStaticReplayRows(){
        var sdk=new MysqlAdvisor();var id=col("id","int",null,null);
        var bits=col("col","bit",null,null);bits[9]="bit(1)";
        f.columnsByTable=Map.of(
                "t1",List.of(id,col("title","varchar","utf8","utf8_general_ci")),
                "t2",List.of(id,col("title","varchar","utf8mb4","utf8mb4_general_ci")),
                "t3",List.of(id,col("title","varchar","utf8","utf8_bin")),
                "t4",List.of(id,bits));
        for(String sql:List.of("SELECT * FROM t1 WHERE title >= 60;","SELECT * FROM t1, t2 WHERE t1.title = t2.title;",
                "SELECT * FROM t1, t3 WHERE t1.title = t3.title;","SELECT * FROM t1 WHERE title in (60, '60');",
                "SELECT * FROM t1 WHERE title in (60);","SELECT * FROM t4 WHERE col = '1'")){
            var r=sdk.reviewComparisons(f.connection(),sql);
            assertEquals(1,r.findings().size(),sql);assertTrue(Set.of("IMPLICIT_NUMERIC_COMPARISON","ARG.003").contains(r.findings().getFirst().code()));
        }
        assertTrue(sdk.reviewComparisons(f.connection(),"SELECT * FROM t4 WHERE col = 1").findings().isEmpty());
        String nested="SELECT id FROM t2 WHERE EXISTS (SELECT id FROM t1 WHERE title IN ('60',60))";
        assertEquals(1,sdk.reviewComparisons(f.connection(),nested).findings().size());
        assertEquals(1,sdk.reviewComparisons(f.connection(),"SELECT * FROM t1 WHERE title NOT IN ('a',60)").findings().size());
        int calls=f.calls;
        assertThrows(IllegalArgumentException.class,()->sdk.analyze(f.connection(),nested,AnalyzeOptions.DEFAULT));
        assertThrows(IllegalArgumentException.class,()->sdk.explain(f.connection(),nested));
        assertThrows(IllegalArgumentException.class,()->sdk.explainAnalyze(()->{throw new AssertionError("opened");},nested,VerifyOptions.DEFAULT));
        for(String sql:List.of("SELECT * FROM t1 WHERE title IN ('60',60,?)",
                "SELECT * FROM t1 WHERE title IN ('60',60,NOW())","SELECT * FROM t1 WHERE title IN ('60',60) FOR UPDATE"))
            assertThrows(IllegalArgumentException.class,()->sdk.reviewComparisons(f.connection(),sql));
        assertEquals(calls,f.calls);
    }
    @Test void nullSafeComparisonUsesTheSameColumnDefinitionsWithoutExecutingTheQuery(){
        var sdk=new MysqlAdvisor();
        columns("varchar","utf8mb4","utf8mb4_bin","int",null,null);
        for(var sql:List.of("SELECT * FROM t x JOIN t y ON x.key_a <=> y.id",
                "SELECT * FROM t x WHERE x.id <=> '7'","SELECT * FROM t x WHERE '7' <=> x.id"))
            assertEquals(1,sdk.reviewComparisons(f.connection(),sql).findings().size(),sql);
        for(var p:List.of("id <=> NULL","NULL <=> id","id <=> 7","key_a <=> '7'"))
            assertTrue(sdk.reviewComparisons(f.connection(),"SELECT * FROM t WHERE "+p).findings().isEmpty(),p);
        int before=f.calls;
        for(var p:List.of("id <=> ?","id <= > 7","id <=> 7 FOR UPDATE"))
            assertThrows(IllegalArgumentException.class,()->sdk.reviewComparisons(f.connection(),"SELECT * FROM t WHERE "+p));
        assertEquals(before,f.calls);
    }
    @Test void resolvesCorrelatedAndShadowedAliasesInTheirActualBlocks()throws Exception{
        columns("varchar","utf8mb4","utf8mb4_bin","int",null,null);
        String sql="SELECT * FROM t x WHERE EXISTS (SELECT 1 FROM t y WHERE x.key_a<>y.id)";
        var hits=conversion(run(sql));assertEquals(1,hits.size());
        assertTrue(hits.getFirst().evidence().stream().anyMatch(e->e.metric().equals("blockId") && e.value().equals(1)));
        assertTrue(conversion(run("SELECT * FROM t x WHERE EXISTS (SELECT 1 FROM t x WHERE x.key_a=x.key_a)")).isEmpty());
    }
}
