package advisor.core;

import java.util.*;

final class RuntimeRules {
    static List<Finding> run(RuntimePlan plan,VerifyOptions options){
        var out=new ArrayList<Finding>();
        visit(plan.root(),true,options,out);
        return List.copyOf(out);
    }

    private static void visit(RuntimePlan.Node n,boolean root,VerifyOptions options,List<Finding> out){
        if(!n.neverExecuted() && n.loops().orElse(0L)>0 && n.actualRowsPerLoop().isPresent() && n.inclusiveMsPerLoop().isPresent()){
            long loops=n.loops().orElseThrow();
            double actual=n.actualRowsPerLoop().orElseThrow();
            var path=n.path();
            if(n.estimatedRowsPerLoop().isPresent()){
                double est=n.estimatedRowsPerLoop().orElseThrow();
                double small=Math.min(actual,est), large=Math.max(actual,est);
                if(small==0 ? large>0 : large/small>=options.divergenceFactor()){
                    out.add(new Finding("ESTIMATE_ACTUAL_DIVERGENCE",Finding.Severity.WARNING,"每轮估算与实测行数偏离。",
                        List.of(Evidence.plan(path,"estimated_rows_per_loop",est,"rows/loop"),
                                Evidence.plan(path,"actual_rows_per_loop",actual,"rows/loop"),
                                Evidence.plan(path,"loops",loops,"loops")),"检查过滤条件、数据分布与统计信息。"));
                }
            }
            double ms=n.inclusiveMsPerLoop().orElseThrow(), total=ms*loops;
            if(!root && (total>=options.hotInclusiveMs() || loops>=options.hotLoops())){
                var evidence=new ArrayList<Evidence>();
                evidence.add(Evidence.plan(path,"inclusive_ms_per_loop",ms,"ms/loop"));
                evidence.add(Evidence.plan(path,"loops",loops,"loops"));
                if(Double.isFinite(total))evidence.add(Evidence.plan(path,"inclusive_total_ms",total,"ms"));
                out.add(new Finding("HOT_RUNTIME_ITERATOR",Finding.Severity.INFO,"节点累计包含耗时或循环次数达到筛查阈值。",
                    evidence,"结合子节点复核；包含时间不代表该节点的独占耗时。"));
            }
        }
        for(var child:n.children())visit(child,false,options,out);
    }
}
