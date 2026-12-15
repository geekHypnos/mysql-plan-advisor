package advisor.workload;

import static advisor.workload.PtDigestReaderTest.*;
import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class OptimizationCoverageTest {
    @Test void allImportedEvenWhenFilteredAndOneTemplateHasThreeCandidates() throws Exception {
        var digest=read(report(row("C","40"),row("A","100"),row("B","60")));
        var report=OptimizationCoverage.summarize(new PtDigestReader.Digest(digest.classes(),new BigDecimal("800")),
                List.of(new OptimizationCoverage.Outcome("A",true,false,false,false,false,false,"NO_MATCH"),
                        new OptimizationCoverage.Outcome("B",true,true,true,true,true,true,"RECOMMENDED")));
        assertEquals(3,report.importedTemplates());
        assertEquals(new BigDecimal("200"),report.importedSeconds());
        var win=report.stages().get("recommended");
        assertEquals(1,win.templates());
        assertEquals(new BigDecimal("33.33"),win.templatePct());
        assertEquals(new BigDecimal("30.00"),win.secondsPct());
        assertEquals(2,report.stages().get("diagnosed").templates());
        assertEquals(List.of("A","C"),report.uncovered().stream().map(OptimizationCoverage.Gap::checksum).toList());
        assertEquals(Map.of("NO_MATCH",1,"NOT_SELECTED",1),report.reasons());
    }
    @Test void replayCountsOneTemplateAndNeverIncreasesRecommended()throws Exception{
        var digest=read(report(row("A","70"),row("B","20"),row("C","10")));
        for(boolean complete:List.of(false,true)){
            var outcomes=List.of(new OptimizationCoverage.Outcome("A",true,true,true,true,complete,false,
                            complete?"ALL_SAMPLED_GAIN":"INCOMPLETE_COUNTERS"),
                    new OptimizationCoverage.Outcome("B",false,false,false,false,false,false,"REPLAY_MISSING"));
            var report=OptimizationCoverage.replay(digest,outcomes,Set.of("A"));
            assertEquals(3,report.importedTemplates());
            assertEquals(0,report.stages().get("recommended").templates());
            assertEquals(complete?1:0,report.stages().get("measured").templates());
            assertEquals(complete?"70.00":"0.00",report.stages().get("allSampledGain").secondsPct().toString());
            assertEquals(1,report.reasons().get("NOT_SELECTED"));
        }
    }
    @Test void emptyZeroAndAnonymousInputs()throws Exception{
        var empty=OptimizationCoverage.summarize(read(report()),List.of());
        assertNull(empty.stages().get("measured").templatePct());
        var zero=OptimizationCoverage.summarize(read(report(row("A","0"))),List.of());
        assertNull(zero.stages().get("generated").secondsPct());
        var anon=fixture("json-anon");
        assertEquals(anon.classes().size(),OptimizationCoverage.summarize(anon,List.of()).uncovered().size());
        assertThrows(java.io.IOException.class,()->read(report(row("A","1").replace("\"query_count\":2,",""))));
    }
    @Test void duplicateForeignOrImpossibleStageCannotInflateCoverage()throws Exception{
        var d=read(report(row("B","1")));
        var hit=new OptimizationCoverage.Outcome("B",true,true,true,true,true,true,"RECOMMENDED");
        assertThrows(IllegalArgumentException.class,()->OptimizationCoverage.summarize(d,List.of(hit,hit)));
        assertThrows(IllegalArgumentException.class,()->OptimizationCoverage.summarize(read(report()),List.of(hit)));
        assertThrows(IllegalArgumentException.class,()->new OptimizationCoverage.Outcome("B",true,true,true,true,false,true,"RECOMMENDED"));
    }
}
