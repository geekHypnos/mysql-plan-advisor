package advisor.cli;

import advisor.core.IndexCandidate;
import advisor.internal.IndexEvidence;
import advisor.workload.PtDigestReader.Digest;
import advisor.workload.PtDigestReader.Template;
import advisor.workload.WorkloadRanking;
import java.math.BigDecimal;
import java.util.*;

/** Candidate-only marginal CPU: merge and render an already captured synthetic batch, no JDBC. */
public final class IndexSummaryOverhead {
    public static void main(String[] args)throws Exception{
        var templates=new ArrayList<Template>();
        var facts=new ArrayList<List<IndexEvidence>>();
        for(int i=0;i<50;i++){
            templates.add(new Template("T"+i,"synthetic",1,BigDecimal.ONE,null,null,null));
            facts.add(List.of(new IndexEvidence("t",List.of("a"+(i%10)),Map.of(),
                new IndexCandidate.Source(0,"u"),Set.of("JOIN"),"NEEDS_TEST","v1")));
        }
        var digest=new Digest(templates,BigDecimal.valueOf(50));
        var top=WorkloadRanking.top(digest,50);
        long[] samples=new long[200];
        for(int i=-100;i<samples.length;i++){
            long start=System.nanoTime();
            var summary=new WorkloadIndexSummary("db");
            for(int j=0;j<templates.size();j++)summary.accept("T"+j,facts.get(j));
            var doc=summary.report(digest,top);
            WorkloadOnline.JSON.writeValueAsBytes(doc);
            if(i>=0)samples[i]=System.nanoTime()-start;
            if(doc.path("groups").size()!=10)throw new AssertionError();
        }
        Arrays.sort(samples);
        System.out.println(WorkloadOnline.JSON.writeValueAsString(Map.of("templates",50,"keys",10,
            "scope","MERGE_AND_JSON_ONLY","warmup",100,"rounds",200,"p50Ns",samples[99],"p95Ns",samples[189])));
    }
}
