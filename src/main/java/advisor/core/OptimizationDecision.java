package advisor.core;

import java.math.BigDecimal;
import java.util.*;

/** Deterministic policy over paired, statement-level observations. No optimizer estimates. */
public final class OptimizationDecision {
    private OptimizationDecision(){}
    public record Sample(Long rowsExamined,Double serverMs,String reasonCode){}
    public record Candidate(String id,List<Sample> samples,String failure){
        public Candidate { samples=List.copyOf(samples); }
    }
    public record Thresholds(int rounds,int minPairedWins,int minPct,int minMs,int minSeparationPct){}
    public static final Thresholds POLICY=new Thresholds(8,6,10,1,5);
    public record Score(String id,String reasonCode,Integer wins,BigDecimal serverMsDelta,BigDecimal rowsDelta){}
    public record Decision(String status,String reasonCode,String explanation,String winner,List<String> leaders,
                           List<Score> scores,Thresholds thresholds){
        public Decision { leaders=List.copyOf(leaders);scores=List.copyOf(scores); }
    }
    private record Median(BigDecimal ms,BigDecimal rows){}
    private record Leader(String id,BigDecimal ms){}
    private static BigDecimal median(List<BigDecimal> numbers){
        var values=numbers.stream().sorted().toList();
        int half=values.size()/2;
        return values.get(half).add(values.get(half-1)).divide(BigDecimal.TWO);
    }
    private static String invalid(List<Sample> rounds){
        if(rounds.size()!=POLICY.rounds())return "INCOMPLETE_ROUNDS";
        for(var s:rounds){
            if(s.reasonCode()!=null)return s.reasonCode();
            if(s.rowsExamined()==null || s.rowsExamined()<0 || s.serverMs()==null ||
                    !Double.isFinite(s.serverMs()) || s.serverMs()<=0)return "INCOMPLETE_COUNTERS";
        }
        return null;
    }
    private static Median medians(List<Sample> rounds){
        return new Median(median(rounds.stream().map(r->BigDecimal.valueOf(r.serverMs())).toList()),
                median(rounds.stream().map(r->BigDecimal.valueOf(r.rowsExamined())).toList()));
    }
    private static boolean below(BigDecimal gain,BigDecimal reference,int pct){
        return gain.movePointRight(2).compareTo(reference.multiply(BigDecimal.valueOf(pct)))<0;
    }
    public static Decision decide(List<Sample> source,List<Candidate> candidates){
        if(candidates.isEmpty())return new Decision("NO_ELIGIBLE_CANDIDATE","NO_ELIGIBLE_CANDIDATE",
                "没有满足准入条件的候选，见各规则原因。",null,List.of(),List.of(),POLICY);
        var ids=new HashSet<String>();
        var scores=new ArrayList<Score>();
        var qualified=new ArrayList<Leader>();
        String missing=null;
        boolean mismatch=false;
        String baseFailure=invalid(source);
        for(var c:candidates){
            if(c.id()==null || c.id().isBlank() || !ids.add(c.id()))throw new IllegalArgumentException("候选编号无效或重复");
            String reason=c.failure();
            if(reason==null)reason=baseFailure==null?invalid(c.samples()):baseFailure;
            if(reason!=null){
                if(reason.equals("RESULT_MISMATCH"))mismatch=true;
                else if(missing==null)missing=reason;
                scores.add(new Score(c.id(),reason,null,null,null));continue;
            }
            var base=medians(source);
            var trial=medians(c.samples());
            int wins=0;
            for(int i=0;i<source.size();i++)if(c.samples().get(i).serverMs()<source.get(i).serverMs())wins++;
            var gain=base.ms().subtract(trial.ms());
            var extra=trial.rows().subtract(base.rows());
            if(extra.signum()>0)reason="MORE_ROWS_EXAMINED";
            else if(wins<POLICY.minPairedWins())reason="TOO_FEW_PAIRED_WINS";
            else if(gain.compareTo(BigDecimal.valueOf(POLICY.minMs()))<0 || below(gain,base.ms(),POLICY.minPct()))
                reason="BELOW_TIME_THRESHOLD";
            else {reason="QUALIFIED";qualified.add(new Leader(c.id(),trial.ms()));}
            scores.add(new Score(c.id(),reason,wins,gain.negate(),extra));
        }
        if(missing!=null)return new Decision("INCONCLUSIVE",missing,
                "组内有候选未完成验证或实测指标缺失；核对权限、预算和计数来源，不选最优。",null,List.of(),scores,POLICY);
        if(qualified.isEmpty()){
            if(mismatch)return new Decision("RESULT_MISMATCH","RESULT_MISMATCH","有候选改变结果，且其余候选均未达标。",null,List.of(),scores,POLICY);
            return new Decision("NO_GAIN","NO_GAIN","结果一致，但耗时、配对胜次或检查行数未满足门槛。",null,List.of(),scores,POLICY);
        }
        qualified.sort(Comparator.comparing(Leader::ms).thenComparing(Leader::id));
        var first=qualified.getFirst();
        var leaders=qualified.stream().filter(x->below(x.ms().subtract(first.ms()),x.ms(),POLICY.minSeparationPct()))
                .map(Leader::id).toList();
        if(leaders.size()>1)return new Decision("TIE","TIE","领先候选耗时过于接近，不指定唯一推荐。",null,leaders,scores,POLICY);
        return new Decision("RECOMMENDED","RECOMMENDED","该快照下结果一致，检查行数未增加，耗时及配对胜次达标。",
                first.id(),leaders,scores,POLICY);
    }
}
