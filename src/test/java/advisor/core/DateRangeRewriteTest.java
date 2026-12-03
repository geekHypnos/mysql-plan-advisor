package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class DateRangeRewriteTest {
    private static final String BEFORE="SELECT '🐈 DATE(t.d)' FROM t WHERE (id=5 OR ";
    private static final String TERM="DATE( t.d ) = '2024-02-29'";
    private static final String AFTER=") AND id>0 ORDER BY id;";
    private static final String SQL=BEFORE+TERM+AFTER;
    private static final String PLAN="{\"query_block\":{\"message\":\"fixture\"}}";
    private static final String DAY="DATE_EQ_TO_RANGE";
    private static MetadataReader metadata(String type){
        return new MetadataReader(Map.of("t",Map.of("d",type,"id","int")),Map.of("t",List.of()),List.of());
    }
    private static AnalysisReport report(String sql,MetadataReader metadata){
        return MysqlAdvisor.report(SelectGuard.parse(sql),JsonPlanParser.parse(PLAN),AnalyzeOptions.DEFAULT,metadata);
    }
    private static void refused(String sql,MetadataReader metadata,String reason){
        var r=report(sql,metadata);
        assertTrue(r.findings().stream().anyMatch(f->f.code().equals("NON_SARGABLE_PREDICATE")));
        assertTrue(r.rewriteCandidates().isEmpty());
        assertTrue(r.warnings().stream().anyMatch(w->w.contains(DAY) && w.contains(reason)),r.warnings().toString());
    }
    @Test void diagnosticAndCandidateReuseTheOriginalBoundMatch(){
        var q=SelectGuard.parse(SQL);
        var md=metadata("datetime");
        var facts=ColumnResolver.resolve(q,md.columns());
        var matches=SqlRules.run(q,facts,AnalyzeOptions.DEFAULT,md);
        assertEquals(1,matches.ranges().size());
        var m=matches.ranges().getFirst();
        assertTrue(facts.predicates().stream().anyMatch(p->p.expression()==m.predicate()));
        assertSame(facts.bindings().get(m.column().node()),m.column());
        var hit=matches.findings().stream().filter(f->f.code().equals("NON_SARGABLE_PREDICATE")).findFirst().orElseThrow();
        var c=SqlRewriter.candidates(q,facts.blockCount(),matches.ranges(),md,new ArrayList<>()).getFirst();
        assertSame(m.span(),hit.evidence().getFirst().span());assertSame(m.span(),c.sourceSpan());
        assertEquals(new Evidence.Span(BEFORE.length(),BEFORE.length()+TERM.length()),c.sourceSpan());
        assertEquals(TERM,hit.evidence().getFirst().value());
        assertEquals(BEFORE+"(t.d >= '2024-02-29' AND t.d < '2024-03-01')"+AFTER,c.candidateSql());
        assertEquals(DAY,c.ruleCode());assertEquals("PENDING_VALIDATION",c.status());
    }
    @ParameterizedTest @CsvSource({"1000-01-01,1000-01-02","2023-12-31,2024-01-01","9999-12-30,9999-12-31"})
    void supportedEdges(String date,String next){
        var sql="select d from t where DATE(d)='"+date+"'";
        assertEquals("select d from t where (d >= '"+date+"' AND d < '"+next+"')",
                report(sql,metadata("datetime")).rewriteCandidates().getFirst().candidateSql());
    }
    @ParameterizedTest @CsvSource({"2023-02-29,公历","2024-00-10,公历","2024-02-30,公历","2024-2-9,YYYY-MM-DD","0999-12-31,YYYY-MM-DD","9999-12-31,次日"})
    void rejectsInvalidLiteral(String date,String reason){refused(SQL.replace("2024-02-29",date),metadata("datetime"),reason);}
    @ParameterizedTest @ValueSource(strings={"date","timestamp","varchar"})
    void declinesOtherTypes(String type){refused(SQL,metadata(type),type.toUpperCase(Locale.ROOT));}
    @Test void requiresOneMatchAndOneBoundBaseTable(){
        var m=metadata("datetime");
        refused(SQL,MetadataReader.EMPTY,"元数据");
        refused("select id from t where DATE(missing)='2024-02-29'",m,"绑定");
        refused("select x.id from t x join t y on x.id=y.id where DATE(x.d)='2024-02-29'",m,"JOIN");
        refused("select id from t where DATE(d)='2024-02-29' and exists(select 1)",m,"多个查询块");
        refused("select id from t where DATE(d)='2024-02-29' or YEAR(d)=2024",m,"多个");
    }
    @ParameterizedTest @ValueSource(strings={"select DATE(d) from t","select d from t where DATE(YEAR(d))='2024-02-29'",
        "select d from t where DATE(d,id)='2024-02-29'","select d from t where unknown_func(DATE(d))='2024-02-29'",
        "select d from t where DATE(d)>'2024-02-29'"})
    void noGeneralFunctionAdmission(String sql){assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline(sql));}
    @Test void shadowedDatetimeNeverUsesThePersistentDictionary() throws Exception {
        var f=new advisor.mysql.BorrowedConnectionTest.Fake();
        f.expectedSql="SELECT d FROM t WHERE DATE(d)='2024-02-29'";
        f.tableDefinition="CREATE TEMPORARY TABLE t(d VARCHAR(32))";
        f.columnRows=Collections.singletonList(new String[]{"d","datetime","YES"});
        var result=new MysqlAdvisor().analyze(f.connection(),f.expectedSql,AnalyzeOptions.DEFAULT);
        assertTrue(result.findings().stream().anyMatch(hit->hit.code().equals("NON_SARGABLE_PREDICATE")));
        assertTrue(result.rewriteCandidates().isEmpty());
        assertTrue(result.indexCandidates().isEmpty());
        assertTrue(f.queries.contains("SHOW CREATE TABLE `t`"));
        assertFalse(f.queries.stream().anyMatch(q->q.contains("information_schema.")));
        assertEquals(0,f.closed);
    }
    @Test void placeholderOnlyWorksOffline(){
        String sql="select d from t where DATE(d)=?";
        var sdk=new MysqlAdvisor();var offline=sdk.analyzeExplain(sql,PLAN);
        assertTrue(offline.findings().stream().anyMatch(f->f.code().equals("NON_SARGABLE_PREDICATE")));
        assertTrue(offline.rewriteCandidates().isEmpty());
        assertThrows(UnboundParameterException.class,()->sdk.analyzeOwned(()->{throw new AssertionError("opened connection");},sql,AnalyzeOptions.DEFAULT));
        assertThrows(UnboundParameterException.class,()->sdk.explain(null,sql));
        assertThrows(UnboundParameterException.class,()->sdk.explainAnalyze(()->{throw new AssertionError("opened connection");},sql,null));
    }
}
