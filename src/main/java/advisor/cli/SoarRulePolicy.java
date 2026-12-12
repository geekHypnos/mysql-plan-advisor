package advisor.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** Fixed SOAR c12ae96: ignore before resolving conflicts; never discard the raw evidence. */
final class SoarRulePolicy {
    private SoarRulePolicy(){}
    private static final Properties LEVELS=loadLevels();
    private static Properties loadLevels(){
        var levels=new Properties();
        try(var in=Objects.requireNonNull(SoarRulePolicy.class.getResourceAsStream("fixed-severity.properties"))){
            levels.load(in);
        }catch(java.io.IOException bad){throw new ExceptionInInitializerError(bad);}
        return levels;
    }
    private static final String[][] CONFLICTS={
        {"KWR.001","ERR.000"},{"SUB.001","ARG.005","JOI.006"},{"SUB.004","SUB.001"},
        {"KEY.007","KEY.002"},{"JOI.002","JOI.006"},{"JOI.008","JOI.007"}
    };
    static boolean ignored(String code,List<String> rules){
        return rules.stream().map(s->s.replaceAll("^\\*+|\\*+$","")).anyMatch(s->!s.isEmpty()&&!s.equals("OK")&&code.startsWith(s));
    }
    static void apply(ObjectNode item,List<String> ignored){
        var original=item.withArray("findings");var active=new HashSet<String>();var reasons=new HashMap<String,String>();
        for(var finding:original){
            var code=finding.path("code").asText();
            if(code.equals("IMPLICIT_NUMERIC_COMPARISON")){
                ((ObjectNode)finding).put("nativeCode",code).put("code","ARG.003").put("severity",LEVELS.getProperty("ARG.003"));
                code="ARG.003";
            }
            var level=LEVELS.getProperty(code);
            if(level!=null && !finding.has("severity"))((ObjectNode)finding).put("severity",level);
            if(ignored(code,ignored))reasons.put(code,"IGNORE_RULE");
            else active.add(code);
        }
        for(var conflict:CONFLICTS)if(active.contains(conflict[0])){
            for(int i=1;i<conflict.length;i++)if(active.remove(conflict[i]))reasons.put(conflict[i],conflict[0]);
        }
        var kept=item.putArray("findings");var suppressed=item.withArray("suppressedFindings");
        for(JsonNode finding:original){
            var reason=reasons.get(finding.path("code").asText());
            if(reason==null)kept.add(finding);
            else suppressed.addObject().put("reason",reason).set("finding",finding);
        }
        if(!kept.isEmpty()&&item.at("/diagnosis/reasonCode").asText().equals("NO_STATIC_FINDING"))
            ((ObjectNode)item.get("diagnosis")).put("reasonCode","STATIC_FINDINGS").put("explanation","固定版兼容规则命中；不是实际扫描或耗时证据。");
        if(!suppressed.isEmpty() && kept.isEmpty() && item.at("/diagnosis/reasonCode").asText().equals("STATIC_FINDINGS"))
            ((ObjectNode)item.get("diagnosis")).put("reasonCode","FINDINGS_SUPPRESSED").put("explanation","已审核；所有命中均按规则策略隐藏，原证据保留。");
    }
}
