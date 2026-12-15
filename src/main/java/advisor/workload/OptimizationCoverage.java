package advisor.workload;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.function.Predicate;

/** One observation per imported class, never one per candidate. Not an estimate of savings. */
public final class OptimizationCoverage {
    private OptimizationCoverage() {}
    public record Outcome(String checksum,boolean diagnosed,boolean generated,boolean admitted,
                          boolean equalResults,boolean measured,boolean recommended,String reasonCode) {
        public Outcome {
            if (checksum==null || reasonCode==null || reasonCode.isBlank() || admitted&&!generated
                    || equalResults&&!admitted || measured&&!admitted || recommended&&(!measured||!equalResults))
                throw new IllegalArgumentException("无效的模板优化阶段");
        }
    }
    public record Count(int templates,BigDecimal seconds,BigDecimal templatePct,BigDecimal secondsPct) {}
    public record Gap(String checksum,BigDecimal seconds,String reasonCode) {}
    public record Summary(int importedTemplates,BigDecimal importedSeconds,Map<String,Count> stages,
                          Map<String,Integer> reasons,List<Gap> uncovered) {}

    public static Summary summarize(PtDigestReader.Digest digest,List<Outcome> outcomes) {
        return summarize(digest,outcomes,null);
    }
    public static Summary summarize(PtDigestReader.Digest digest,List<Outcome> outcomes,Set<String> located) {
        return summarize(digest,outcomes,located,false);
    }
    public static Summary replay(PtDigestReader.Digest digest,List<Outcome> outcomes,Set<String> located){
        return summarize(digest,outcomes,located,true);
    }
    private static Summary summarize(PtDigestReader.Digest digest,List<Outcome> outcomes,Set<String> located,boolean replay){
        Predicate<Outcome> gain=o->o.measured() && o.equalResults() && o.reasonCode().equals("ALL_SAMPLED_GAIN");
        var inputs=new HashMap<String,BigDecimal>();
        BigDecimal total=BigDecimal.ZERO;
        for (var t:digest.classes()) {
            if(inputs.putIfAbsent(t.checksum(),t.seconds())!=null)throw new IllegalArgumentException("重复导入模板");
            total=total.add(t.seconds());
        }
        var seen=new HashSet<String>();
        var gaps=new ArrayList<Gap>();
        for(var o:outcomes) {
            if(!inputs.containsKey(o.checksum()) || !seen.add(o.checksum()))
                throw new IllegalArgumentException("未知或重复的模板结果");
            if(replay?!gain.test(o):!o.recommended())gaps.add(new Gap(o.checksum(),inputs.get(o.checksum()),o.reasonCode()));
        }
        inputs.forEach((key,seconds)->{
            if(!seen.contains(key))gaps.add(new Gap(key,seconds,"NOT_SELECTED"));
        });
        gaps.sort(Comparator.comparing(Gap::seconds).reversed().thenComparing(Gap::checksum));
        var reasons=new TreeMap<String,Integer>();
        for(var gap:gaps)reasons.merge(gap.reasonCode(),1,Integer::sum);
        Map<String,Predicate<Outcome>> tests=new LinkedHashMap<>();
        tests.put("diagnosed",Outcome::diagnosed);
        if(located!=null)tests.put("located",o->located.contains(o.checksum()));
        tests.put("generated",Outcome::generated);
        tests.put("admitted",Outcome::admitted);
        tests.put("equalResults",Outcome::equalResults);
        tests.put("measured",Outcome::measured);
        tests.put("recommended",replay?o->false:Outcome::recommended);
        if(replay)tests.put("allSampledGain",gain);
        var stages=new LinkedHashMap<String,Count>();
        for(var entry:tests.entrySet()){
            var selected=outcomes.stream().filter(entry.getValue()).toList();
            var seconds=selected.stream().map(o->inputs.get(o.checksum())).reduce(BigDecimal.ZERO,BigDecimal::add);
            stages.put(entry.getKey(),new Count(selected.size(),seconds,
                    percent(BigDecimal.valueOf(selected.size()),BigDecimal.valueOf(inputs.size())),percent(seconds,total)));
        }
        return new Summary(inputs.size(),total,Collections.unmodifiableMap(stages),Collections.unmodifiableMap(reasons),
                List.copyOf(gaps.subList(0,Math.min(gaps.size(),10))));
    }
    private static BigDecimal percent(BigDecimal n,BigDecimal d){
        return d.signum()==0?null:n.movePointRight(2).divide(d,2,RoundingMode.HALF_UP);
    }
}
