package advisor.cli;

import com.fasterxml.jackson.databind.JsonNode;
import advisor.core.OptimizationDecision;
import java.math.BigDecimal;
import static advisor.core.OptimizationDecision.POLICY;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import static advisor.cli.WorkloadOnline.JSON;
import static advisor.cli.GroupedYearComparison.median;

/** Two independent clone orders, not sixteen paired observations. */
public final class IndexMatrix {
    private static final String GAIN="OBSERVED_READ_GAIN", LOSS="READ_REGRESSION", NONE="NO_CLEAR_GAIN", UNKNOWN="INCONCLUSIVE";
    static String summarize(ObjectNode cell){
        if(cell.hasNonNull("reasonCode"))return cell.get("reasonCode").asText();
        var rounds=cell.path("rounds");
        if(!rounds.isArray()||rounds.size()!=8)return "MISSING_ROUNDS";
        double[] times=new double[8],rows=new double[8];
        for(int i=0;i<8;i++){
            var run=rounds.get(i);
            if(run.hasNonNull("reasonCode"))return run.get("reasonCode").asText();
            times[i]=run.path("serverMs").asDouble(-1);
            rows[i]=run.path("rowsExamined").asDouble(-1);
            if(!Double.isFinite(times[i])||times[i]<=0||rows[i]<0||!run.path("rowsExamined").isIntegralNumber())return "INCOMPLETE_COUNTERS";
        }
        cell.put("serverMsMedian",median(times)).put("rowsExaminedMedian",median(rows));
        return cell.path("resultRows").asInt(-1)<=0?"EMPTY_OR_UNKNOWN_RESULT":null;
    }
    private static List<OptimizationDecision.Sample> samples(JsonNode cell){
        var list=new ArrayList<OptimizationDecision.Sample>();
        for(var r:cell.get("rounds"))list.add(new OptimizationDecision.Sample(r.get("rowsExamined").longValue(),r.get("serverMs").doubleValue(),null));
        return list;
    }
    private static boolean threshold(double baseline,double after){
        var base=BigDecimal.valueOf(baseline);
        var diff=BigDecimal.valueOf(after).subtract(base).abs();
        return diff.compareTo(BigDecimal.valueOf(POLICY.minMs()))>=0 &&
            diff.movePointRight(2).compareTo(base.multiply(BigDecimal.valueOf(POLICY.minPct())))>=0;
    }
    private static String compare(String edge,ObjectNode cells,ObjectNode row){
        var a=cells.path(edge.substring(0,1));var b=cells.path(edge.substring(1));
        for(var cell:List.of(a,b)){
            if(!(cell instanceof ObjectNode c))return "MISSING_CELL";
            String missing=summarize(c);
            if(missing!=null)return missing;
        }
        double base=a.get("serverMsMedian").asDouble(),after=b.get("serverMsMedian").asDouble();
        double delta=after-base,rows=b.get("rowsExaminedMedian").asDouble()-a.get("rowsExaminedMedian").asDouble();
        row.put("deltaMs",delta).put("deltaRows",rows);
        boolean paired=edge.equals("AB")||edge.equals("CD");
        boolean significant=threshold(base,after);
        if(paired){
            var decision=OptimizationDecision.decide(samples(a),List.of(new OptimizationDecision.Candidate(edge,samples(b),null)));
            var score=decision.scores().getFirst();
            row.put("wins",score.wins());
            if(delta>0&&significant)return LOSS;
            return score.reasonCode().equals("QUALIFIED")?GAIN:score.reasonCode();
        }
        if(delta>0&&significant)return LOSS;
        if(!edge.equals("AD")){
            if(!b.path("selectedNewKey").isBoolean())return "UNKNOWN_KEY";
            if(!b.get("selectedNewKey").asBoolean())return "KEY_NOT_SELECTED";
        }
        if(rows>0)return "MORE_ROWS_EXAMINED";
        return delta<0&&significant?GAIN:NONE;
    }
    private static String classify(String raw){
        return switch(raw){
            case GAIN,LOSS,NONE,"KEY_NOT_SELECTED"->raw;
            case "MORE_ROWS_EXAMINED","TOO_FEW_PAIRED_WINS","BELOW_TIME_THRESHOLD"->NONE;
            default->UNKNOWN;
        };
    }
    public static ObjectNode evaluate(String layout,List<ObjectNode> orders,boolean equal){
        return evaluate(layout,orders,equal,false);
    }
    static ObjectNode dual(String layout,List<ObjectNode> orders){
        return evaluate(layout,orders,true,true);
    }
    private static ObjectNode evaluate(String layout,List<ObjectNode> orders,boolean equal,boolean dual){
        var result=JSON.createObjectNode().put("readVerdict",UNKNOWN);
        if(dual){
            result.put("evidenceCompleteness","PARTIAL").putArray("uncertainEdges");
            if(layout.equals("AC"))result.put("scope","INDEX_ON_ORIGINAL");
        }
        if(!equal)return result.put("readVerdict","RESULT_MISMATCH");
        if(orders.size()!=2)return result.put("reasonCode","MISSING_ORDER");
        if(layout.equals("A"))return result.put("reasonCode","EXISTING_PREFIX_COVERS");
        var edges=result.putObject("edges");
        var status=new LinkedHashMap<String,String>();
        for(String name:layout.equals("AC")?List.of("AC"):List.of("AB","AC","BD","CD","AD")){
            var edge=edges.putObject(name);
            var runs=edge.putArray("runs");
            var values=new HashSet<String>();
            for(var order:orders){
                var row=runs.addObject();
                if(dual){
                    var selected=order.path(name.substring(1)).path("selectedNewKey");
                    if(selected.isBoolean())row.put("selectedNewKey",selected.asBoolean());
                }
                String raw=compare(name,order,row);
                row.put("reasonCode",raw);
                values.add(classify(raw));
            }
            String verdict=values.size()==1?values.iterator().next():UNKNOWN;
            if(values.size()>1)edge.put("reasonCode",values.contains(UNKNOWN)?"MISSING_EVIDENCE":"ORDER_CONFLICT");
            edge.put("status",verdict);status.put(name,verdict);
        }
        boolean incomplete=status.containsValue(UNKNOWN);
        if(dual){
            var uncertain=result.withArray("uncertainEdges");
            status.forEach((name,value)->{if(UNKNOWN.equals(value))uncertain.add(name);});
            if(!incomplete)result.put("evidenceCompleteness","COMPLETE");
            if(layout.equals("AC"))return result.put("readVerdict",status.get("AC"));
        }
        if((dual||!incomplete) && GAIN.equals(status.get("AD")) && GAIN.equals(status.get("BD")) && GAIN.equals(status.get("CD")))
            return result.put("readVerdict","COMBINED_GAIN");
        if(incomplete)return result.put("reasonCode","INCOMPLETE_OR_CONFLICT");
        boolean rewrite=GAIN.equals(status.get("AB")),index=GAIN.equals(status.get("AC"));
        if(rewrite&&index)return result.put("reasonCode","MULTIPLE_OPTIONS");
        if(rewrite||index)return result.put("readVerdict",rewrite?"REWRITE_ONLY":"INDEX_ONLY");
        return result.put("readVerdict",status.entrySet().stream().anyMatch(e->e.getKey().startsWith("A")&&LOSS.equals(e.getValue()))?"REGRESSION":NONE);
    }
    public static String text(ObjectNode result){
        var line=new StringBuilder(result.path("readVerdict").asText()).append(' ').append(result.path("reasonCode").asText());
        result.path("edges").fields().forEachRemaining(entry->{
            line.append(" | ").append(entry.getKey()).append(' ').append(entry.getValue().path("status").asText());
            for(var run:entry.getValue().path("runs")){
                line.append(' ').append(run.path("reasonCode").asText());
                if(run.has("deltaMs"))line.append(String.format(Locale.ROOT,"(%+.3f ms,%+.1f 行)",run.get("deltaMs").asDouble(),run.get("deltaRows").asDouble()));
            }
        });
        return line.toString();
    }
}
