package advisor.mysql;

import advisor.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class NumericComparisonTest {
    final BorrowedConnectionTest.Fake f=new BorrowedConnectionTest.Fake();
    final MysqlAdvisor sdk=new MysqlAdvisor();
    NumericComparisonTest(){
        f.columnRows=List.of(ComparisonMetadataTest.col("label","varchar","utf8mb4","utf8mb4_bin"),
                ComparisonMetadataTest.col("qty","bigint",null,null),ComparisonMetadataTest.col("price","decimal",null,null),
                ComparisonMetadataTest.col("measurement","double",null,null));
    }
    AnalysisReport review(String sql){return sdk.reviewComparisons(f.connection(),sql);}
    @ParameterizedTest @ValueSource(strings={"0.012300","-12.25","+1.25","1.27e-03","-2E+2","12345678901234567890.123456789"})
    void literalEvidenceIsOriginalTextNotAnIeee754Rendering(String number){
        String sql="SELECT '🐈' FROM t WHERE "+number+" <= label";
        var r=review(sql);assertEquals(1,r.findings().size());var hit=r.findings().getFirst();
        assertEquals("IMPLICIT_NUMERIC_COMPARISON",hit.code());
        var e=hit.evidence().stream().filter(v->v.metric().equals("literalFamily")).findFirst().orElseThrow();
        assertEquals(number,sql.substring(e.span().start(),e.span().end()));
        assertEquals(number.toLowerCase(Locale.ROOT).contains("e")?"approximate":"decimal",e.value());
        assertEquals(2,f.queries.size());assertTrue(r.indexCandidates().isEmpty());assertTrue(r.rewriteCandidates().isEmpty());
    }
    @Test void numericColumnFamiliesAreNotAllStringsOrAllDoubles(){
        assertEquals("ARG.003",review("SELECT * FROM t WHERE qty=1e3").findings().getFirst().code());
        assertEquals("ARG.003",review("SELECT * FROM t WHERE qty=-1.50").findings().getFirst().code());
        for(String p:List.of("price=1.50","price=2e-2","measurement=1.50","qty=-4","label='1.50'"))
            assertTrue(review("SELECT * FROM t WHERE "+p).findings().isEmpty(),p);
    }
    @Test void explicitFamilyAuditCoversUpstreamTemporalAndNumericPairingsWithoutClaimingLostPrecision()throws Exception{
        var types=new String[]{"date","time","datetime","timestamp","year","bit","smallint","decimal","float","double","varchar"};
        var okForInteger=Set.of("timestamp","year","bit","smallint");
        var okForString=Set.of("date","time","datetime","timestamp","year","varchar");
        var okForDecimal=Set.of("decimal","float","double");
        for(String type:types){
            f.columnRows=Collections.singletonList(ComparisonMetadataTest.col("v",type,null,null));
            for(String sample:List.of("'2'","2","2.50","25e-1")){
                var compatible=sample.startsWith("'")?okForString:sample.equals("2")?okForInteger:okForDecimal;
                var hits=review("SELECT * FROM t WHERE v="+sample).findings();
                assertEquals(compatible.contains(type)?0:1,hits.size(),type+" vs "+sample);
                if(hits.size()==1 && !type.equals("varchar"))assertEquals(Finding.Severity.INFO,hits.getFirst().severity());
            }
        }
        // The full SOAR family table is advisory and opt-in: DECIMAL = integer may be exact.
        f.columnRows=Collections.singletonList(ComparisonMetadataTest.col("v","decimal",null,null));
        f.expectedSql="SELECT * FROM t WHERE v=2";
        assertTrue(sdk.analyze(f.connection(),f.expectedSql,AnalyzeOptions.DEFAULT).findings().stream().noneMatch(h->h.code().equals("ARG.003")));
    }
    @Test void mixedListPointsAtFirstMismatchingMemberNotQuotedLookalike(){
        String sql="SELECT '🐈' FROM t WHERE label NOT IN ('-1.25', -1.25, 4e2)";
        var hits=review(sql).findings();assertEquals(1,hits.size());
        var ev=hits.getFirst().evidence().stream().filter(e->e.metric().equals("literalFamily")).findFirst().orElseThrow();
        assertEquals(sql.lastIndexOf("-1.25"),ev.span().start());assertEquals("decimal",ev.value());
        assertTrue(review("SELECT * FROM t WHERE price IN (1.25,2.50,2e-1)").findings().isEmpty());
        f.tableDefinition="CREATE TEMPORARY TABLE t(label INT)";
        var r=review(sql);assertTrue(r.findings().isEmpty());assertFalse(r.warnings().isEmpty());
    }
    @Test void notAnExecutionGateOrAnExpressionEvaluator(){
        String sql="SELECT * FROM t WHERE label=1.2E+3";
        assertThrows(IllegalArgumentException.class,()->sdk.analyze(f.connection(),sql,AnalyzeOptions.DEFAULT));
        assertThrows(IllegalArgumentException.class,()->sdk.explain(f.connection(),sql));
        assertThrows(IllegalArgumentException.class,()->sdk.explainAnalyze(()->{throw new AssertionError("opened");},sql,VerifyOptions.DEFAULT));
        for(String p:List.of("label IN (1.2,?)","label=ABS(-1.2)","label=1.2+3","label=1.2 FOR UPDATE","label=1.2; UPDATE t SET qty=2"))
            assertThrows(IllegalArgumentException.class,()->review("SELECT * FROM t WHERE "+p));
        assertEquals(0,f.calls);
    }
}
