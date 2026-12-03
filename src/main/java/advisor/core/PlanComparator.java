package advisor.core;

import java.util.*;
import static advisor.core.ExplainPlan.Operator.*;
import static advisor.core.PlanComparison.Mode.*;

final class PlanComparator {
    private record Side(ExplainPlan.Node root,List<Evidence> evidence,List<String> opaque) {}
    private static Side read(String side,String json){
        try {
            var opaque=new ArrayList<String>();
            var root=JsonPlanParser.parse(json,opaque).root();
            var evidence=new ArrayList<Evidence>();
            collect(root,evidence);
            return new Side(root,evidence,opaque);
        } catch(IllegalArgumentException e){
            throw new IllegalArgumentException(side+": "+e.getMessage(),e);
        }
    }
    private static void collect(ExplainPlan.Node n,List<Evidence> out){
        out.add(Evidence.plan(n.path(),"operator",n.operator().name(),"enum"));
        n.evidence().stream().map(PlanComparator::comparisonUnits).forEach(out::add);
        n.children().forEach(k->collect(k,out));
    }
    static PlanComparison compare(String original,String candidate){
        var a=read("original",original);
        var b=read("candidate",candidate);
        String reason=mismatch(a,b);
        if(reason!=null)return new PlanComparison(SIDE_BY_SIDE,reason,List.of(),a.evidence,b.evidence);
        var fields=new ArrayList<PlanComparison.Field>();
        var x=a.root;
        var y=b.root;
        while(true){
            if(x.operator()==TABLE)
                for(String k:List.of("access_type","key","rows_examined_per_scan"))add(fields,k,x,y);
            for(String k:List.of("using_filesort","using_temporary_table"))
                if(value(x,k).isPresent() || value(y,k).isPresent())add(fields,k,x,y);
            if(x.operator()==TABLE)break;
            x=x.children().getFirst(); y=y.children().getFirst();
        }
        return new PlanComparison(FIELD_COMPARISON,"仅对照结构，不验证基础表身份、结果等价或实际性能。",fields,a.evidence,b.evidence);
    }
    // Comparison reports distinguish estimates per scan from total or measured rows.
    // Keep the existing parseExplain/analyze evidence schema unchanged.
    private static Evidence comparisonUnits(Evidence e){
        return e.metric().equals("rows_examined_per_scan")?
                Evidence.plan(e.path(),e.metric(),e.value(),"rows/scan"):e;
    }
    private static Optional<Evidence> value(ExplainPlan.Node node,String metric){
        return node.evidence().stream().filter(e->metric.equals(e.metric())).findFirst().map(PlanComparator::comparisonUnits);
    }
    private static void add(List<PlanComparison.Field> out,String metric,ExplainPlan.Node a,ExplainPlan.Node b){
        out.add(new PlanComparison.Field(metric,value(a,metric),value(b,metric)));
    }
    private static String mismatch(Side a,Side b){
        if(!a.opaque.isEmpty() || !b.opaque.isEmpty())
            return "未知分支 original="+a.opaque+", candidate="+b.opaque;
        var x=a.root;
        var y=b.root;
        while(true){
            if(x.operator()!=y.operator())return "算子不同："+x.path()+" / "+y.path();
            if(x.operator()==TABLE && x.children().isEmpty() && y.children().isEmpty())
                return x.table().filter(t->!t.isBlank()).isPresent() && x.table().equals(y.table())?null:"表标识不唯一或不同";
            if(x.children().size()!=1 || y.children().size()!=1)
                return "不是单表访问链："+x.path()+" / "+y.path();
            var child=x.children().getFirst();
            if(!Set.of(ORDERING,GROUPING,TABLE).contains(child.operator()))return "不支持配对："+child.path();
            if(x.operator()==TABLE)return "表含额外分支："+x.path();
            x=child; y=y.children().getFirst();
        }
    }
}
