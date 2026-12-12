package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static advisor.core.ReviewLimits.Limit.*;
import static org.junit.jupiter.api.Assertions.*;

class ReviewLimitsTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    boolean hit(String sql,ReviewLimits limits,String code){
        var hits=sql.startsWith("SELECT")?sdk.reviewSql(sql,limits):sdk.reviewMutationSql(sql,limits);
        return hits.stream().anyMatch(h->h.code().equals(code));
    }
    @Test void fixedBatchLimitCountsValuesRowsAndAssignmentFormNotColumns(){
        for(String verb:List.of("INSERT","REPLACE"))for(var c:Map.of(" SET a=1,b=2",1,"(a,b) VALUES(1,2)",1,
                "(a,b) VALUES(1,2),(3,4)",2,"(a) SELECT a FROM u",0).entrySet()){
            String sql=verb+" INTO t"+c.getKey();
            for(int max:List.of(0,1,2)){
                var hits=sdk.reviewMutationSql(sql,DdlReviewPolicy.DEFAULT,new ReviewLimits(Map.of(VALUES_ROWS,max)),true)
                        .stream().filter(f->f.code().equals("ARG.012")).toList();
                assertEquals(c.getValue()>max?1:0,hits.size(),sql);
                if(!hits.isEmpty()){
                    var ev=hits.getFirst().evidence().stream().filter(e->e.metric().equals("input_row_count")).findFirst().orElseThrow();
                    assertEquals(c.getValue(),ev.value());
                }
            }
        }
    }
    @Test void strictThresholdPerRequestAndNoDefaultDrift(){
        Object[][] cases={
            {"SELECT 1",FINGERPRINT_BYTES,"CLA.012",8},
            {"SELECT a FROM t WHERE a IN (1,2)",IN_ITEMS,"ARG.005",2},
            {"INSERT INTO t(a) VALUES(1),(2)",VALUES_ROWS,"ARG.012",2},
            {"REPLACE INTO t(a) VALUES(1,2)",VALUES_ROWS,"ARG.012",1},
            {"CREATE TABLE t(a int,b int,KEY k(a,b))",KEY_PARTS,"KEY.006",2},
            {"ALTER TABLE t ADD INDEX k(a)",KEY_PARTS,"KEY.006",1},
            {"CREATE TABLE t(a int,KEY k(a))",TABLE_KEYS,"KEY.005",1},
            {"CREATE TABLE t(a int,b int)",TABLE_COLUMNS,"COL.006",2},
            {"CREATE TABLE t(a text,b int)",LOB_COLUMNS,"COL.007",1},
            {"SELECT id FROM a WHERE EXISTS(SELECT id FROM b)",JOIN_TABLES,"JOI.005",2},
            {"SELECT DISTINCT COUNT(DISTINCT id) FROM t",DISTINCT_USES,"DIS.001",2},
            {"SELECT 1",ROOT_AND_SUBQUERIES,"SUB.004",1},
            {"SELECT id FROM a WHERE id IN (SELECT id FROM b)",ROOT_AND_SUBQUERIES,"SUB.004",2},
            {"CREATE TABLE t(a VARCHAR(9))",VARCHAR_CHARACTERS,"COL.017",9}
        };
        for(var c:cases){
            var sql=(String)c[0];var limit=(ReviewLimits.Limit)c[1];var code=(String)c[2];int boundary=(int)c[3];
            assertTrue(hit(sql,new ReviewLimits(Map.of(limit,boundary-1)),code),sql);
            assertFalse(hit(sql,new ReviewLimits(Map.of(limit,boundary)),code),sql);
            assertFalse(hit(sql,ReviewLimits.DEFAULT,code),sql);
        }
    }
    @Test void sameInPredicateAcrossReadAndWriteContextsKeepsOriginalEvidence(){
        var limits=new ReviewLimits(Map.of(IN_ITEMS,1));
        String term="a IN (1,2)";
        for(var sql:List.of("UPDATE t SET b=0 WHERE "+term,"DELETE FROM t WHERE "+term,
                "INSERT INTO t(b) SELECT b FROM u WHERE "+term,"REPLACE INTO t(b) SELECT b FROM u WHERE "+term,
                "UPDATE t JOIN u ON "+term+" SET b=0","UPDATE t SET b=("+term+")",
                "SELECT a FROM t ORDER BY ("+term+")")){
            var report=sql.startsWith("SELECT")?sdk.reviewSql(sql,limits):sdk.reviewMutationSql(sql,limits);
            var hits=report.stream().filter(h->h.code().equals("ARG.005")).toList();
            assertEquals(1,hits.size(),sql);
            var span=hits.getFirst().evidence().getFirst().span();
            assertEquals(term,sql.substring(span.start(),span.end()));
        }
        assertTrue(hit("DELETE FROM t WHERE a NOT IN (1,NULL)",limits,"ARG.004"));
        for(var sql:List.of("DELETE FROM t WHERE a NOT IN (1,2)","UPDATE t SET b='a IN (1,2)'",
                "CREATE TABLE t(a int,CHECK (a IN (1,2)))",
                "INSERT INTO t(b) SELECT b FROM u WHERE a IN (SELECT x FROM v)"))
            assertFalse(hit(sql,limits,"ARG.005"));
    }
    @Test void fixedRuleInKeepsLastMatchingSiblingAndItsEvidenceNotEveryNativeWarning(){
        var limits=new ReviewLimits(Map.of(IN_ITEMS,2));
        String prefix="SELECT a FROM t WHERE ";
        for(String[] c:new String[][]{{"a IN (1,2,NULL)","ARG.004","a IN (1,2,NULL)"},
                {"b IN (1,NULL) OR a IN (1,2,3)","ARG.005","a IN (1,2,3)"},
                {"a IN (1,2,3) OR b IN (1,NULL)","ARG.004","b IN (1,NULL)"}}){
            String sql=prefix+c[0];
            var hits=sdk.reviewSql(sql,limits,true).stream().filter(f->Set.of("ARG.004","ARG.005").contains(f.code())).toList();
            assertEquals(List.of(c[1]),hits.stream().map(Finding::code).toList());
            var span=hits.getFirst().evidence().getFirst().span();
            assertEquals(c[2],sql.substring(span.start(),span.end()));
        }
        assertTrue(hit(prefix+"a IN (1,2,NULL)",limits,"ARG.005"));
    }
    @Test void callerCannotMutatePolicyAndInvalidLimitsFailEarly(){
        var mutable=new HashMap<ReviewLimits.Limit,Integer>();mutable.put(TABLE_COLUMNS,0);
        var limits=new ReviewLimits(mutable);mutable.put(TABLE_COLUMNS,100);
        assertTrue(hit("CREATE TABLE t(a int)",limits,"COL.006"));
        assertThrows(IllegalArgumentException.class,()->new ReviewLimits(Map.of(IN_ITEMS,-1)));
    }
}
