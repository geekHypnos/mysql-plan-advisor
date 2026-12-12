package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OptimizationCandidatesTest {
    static final String DATE="DATE(created_at)='2024-02-29'";
    static final String OR="state=1 OR state=2";
    static final String SQL="SELECT id FROM orders WHERE "+DATE+" AND ("+OR+")";
    static MetadataReader metadata(String date,String state){
        return new MetadataReader(Map.of("orders",Map.of("id","int","created_at",date,"state",state)),Map.of("orders",List.of()),List.of());
    }
    static OptimizationCandidates options(String sql,MetadataReader md,boolean validDates){
        var q=SelectGuard.parseForAnalysis(sql);
        var a=MysqlAdvisor.assess(q,JsonPlanParser.parse("{\"query_block\":{\"message\":\"test\"}}"),AnalyzeOptions.DEFAULT,md);
        return OptimizationCandidates.generate(q,a.report(),a.matches(),md,validDates);
    }
    @Test void threeOrderedChoicesKeepOriginalSpansAndStableIds(){
        var md=metadata("datetime","int");
        var result=options(SQL,md,true);
        String a=SQL.replace(DATE,"(created_at >= '2024-02-29' AND created_at < '2024-03-01')");
        String b=SQL.replace(OR,"state IN (1, 2)");
        String c=a.replace(OR,"state IN (1, 2)");
        assertEquals(List.of(a,b,c),result.choices().stream().map(x->x.sql()).toList());
        assertEquals(List.of("C1","C2","C3"),result.choices().stream().map(x->x.id()).toList());
        var combined=result.choices().getLast();
        assertEquals(List.of(DATE,OR),combined.edits().stream().map(x->SQL.substring(x.span().start(),x.span().end())).toList());
        assertEquals(result,options(SQL,md,true));
        assertTrue(options(c,md,true).choices().isEmpty());
        assertEquals(c,options(b,md,true).choices().getFirst().sql());
        assertEquals(c,options(a,md,true).choices().getFirst().sql());
    }
    @Test void independentBranchesAndNoGuessing(){
        var md=metadata("datetime","int");
        for(var sql:List.of(SQL.replace("2024-02-29","2023-02-29"),SQL.replace("2024-02-29","9999-12-31"))){
            var result=options(sql,md,true);
            assertEquals(1,result.choices().size());
            assertTrue(result.choices().getFirst().sql().contains(" IN "));
        }
        assertEquals("DATE_INTEGRITY_UNKNOWN",options(SQL,md,false).skips().getFirst().reasonCode());
        assertEquals(1,options(SQL,md,false).choices().size());
        assertEquals(1,options(SQL,metadata("timestamp","int"),true).choices().size());
        assertEquals(1,options(SQL,metadata("datetime","varchar"),true).choices().size());
        for(String bad:List.of("state=1 OR id=2","state=1 OR state='2'",
                "state=1 OR state=2147483648")){
            var result=options(SQL.replace(OR,bad),md,true);
            assertEquals(1,result.choices().size(),bad);
            assertFalse(result.choices().getFirst().sql().contains(DATE));
        }
        assertTrue(options(SQL.replace(" AND "," OR "),md,true).choices().isEmpty());
        assertTrue(options(SQL.replace("2024-02-29","2024-12-31"),md,true).choices().getLast().sql().contains("2025-01-01"));
        assertEquals(3,options(SQL.replace(DATE+" AND ("+OR+")","("+OR+") AND "+DATE),md,true).choices().size());
    }
    @Test void unsupportedSourcesNeverBecomeCandidates(){
        for(String bad:List.of("state=1 OR state=NULL","state=1 OR state IN (2,NULL)","state=1 /* hidden */ OR state=2")){
            assertThrows(IllegalArgumentException.class,()->options(SQL.replace(OR,bad),metadata("datetime","int"),true),bad);
        }
    }
    @Test void duplicateUnchangedOverlappingAndUnsafeInputsHaveExplicitReasons(){
        var out=new ArrayList<OptimizationCandidates.Choice>();
        var skips=new ArrayList<OptimizationCandidates.Skip>();
        var sql="SELECT id FROM orders WHERE "+OR;
        var span=new Evidence.Span(sql.indexOf(OR),sql.length());
        var after=sql.replace(OR,"state IN (1, 2)");
        var edit=new RewriteCandidate("OR_EQ_TO_IN",0,span,after,"PENDING_VALIDATION",List.of(),List.of());
        OptimizationCandidates.add(sql,List.of(edit),out,skips);
        OptimizationCandidates.add(sql,List.of(edit),out,skips);
        OptimizationCandidates.add(sql,List.of(edit,edit),out,skips);
        OptimizationCandidates.add(sql,List.of(new RewriteCandidate("preview",0,span,after,"FORMAT_ONLY",List.of(),List.of())),out,skips);
        OptimizationCandidates.add(sql,List.of(new RewriteCandidate("same",0,span,sql,"PENDING_VALIDATION",List.of(),List.of())),out,skips);
        assertEquals(1,out.size());
        assertEquals(List.of("DUPLICATE_CANDIDATE","EDIT_CONFLICT","EDIT_CONFLICT","UNCHANGED_SQL"),
                skips.stream().map(s->s.reasonCode()).toList());
    }
    @Test void moreThanThreeIndependentRewritesStayBounded(){
        var r=options(SQL+" AND (id=2 OR id=4) AND (id=3 OR id=5)",metadata("datetime","int"),true);
        assertEquals(3,r.choices().size());
        assertTrue(r.skips().stream().anyMatch(s->s.reasonCode().equals("CANDIDATE_LIMIT")));
    }
}
