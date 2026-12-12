package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

final class WorkloadPlan {
    private static final ObjectMapper JSON=new ObjectMapper();
    static void screenJson(ObjectNode item,ExplainPlan plan,TraditionalPlan.Options options){
        var screen=item.putObject("jsonPlanScreen").put("format","JSON").put("source","originalPlan")
                .put("selectTypeReason","SELECT_TYPE_UNAVAILABLE");
        findings(screen,"originalPlan",plan.reviewTableAccesses(options));
        screen.set("explanations",JSON.valueToTree(plan.explainAccessTypes(options.accessTypes())));
    }
    private static void findings(ObjectNode out,String source,List<Finding> findings){
        var hits=out.putArray("findings");
        for(var f:findings){
            var h=hits.addObject().put("code",f.code()).put("message",f.message());var loc=h.putArray("locations");
            for(var e:f.evidence()){
                var l=loc.addObject().put("source",source).put("path",e.path()).put("metric",e.metric()).put("unit",e.unit());
                if(e.value() instanceof Number n)l.set("value",JSON.valueToTree(n));
            }
        }
    }
    static void attach(ObjectNode item,TraditionalPlan plan,boolean include){
        var out=item.putObject("traditionalPlan").put("upstreamCode","EXP.000").put("format","TRADITIONAL")
                .put("reasonCode","CAPTURED").put("rowCount",plan.rows().size());
        var rows=out.putArray("rows");
        for(int i=0;i<plan.rows().size();i++){
            var source=plan.rows().get(i);var row=rows.addObject().put("path","rows["+i+"]");
            for(String key:List.of("id","rows","filtered")){
                String v=source.get(key);
                if(v!=null&&v.matches("[0-9]{1,20}(?:\\.[0-9]{1,15})?"))row.put(key,new java.math.BigDecimal(v));
            }
        }
        findings(out,"traditionalPlan",plan.findings());
        out.set("explanations",JSON.valueToTree(plan.explanations())); // only terms from the bundled dictionary
        var session=plan.session();
        if(session!=null){
            var s=out.putObject("session");s.set("unavailable",JSON.valueToTree(session.unavailable()));
            if(session.lastQueryCost()!=null)s.put("lastQueryCost",session.lastQueryCost()).put("lastQueryCostUnit","cost units");
            if(session.warnings()!=null){var warnings=s.putArray("warnings");for(var w:session.warnings())warnings.addObject().put("code",w.code());}
        }
        if(include)item.withObjectProperty("_private").set("traditionalPlan",JSON.valueToTree(plan));
    }
}
