package advisor.workload;

import java.math.*;
import java.util.*;

/** Ranks only imported classes; even a trusted report-wide denominator does not widen that scope. */
public final class WorkloadRanking {
    private WorkloadRanking(){}
    public record Row(int rank,PtDigestReader.Template template,BigDecimal meanMs,BigDecimal sharePct){}
    public record Ranking(int importedCount,String denominatorScope,BigDecimal denominatorSeconds,List<Row> rows){
        public Ranking{rows=List.copyOf(rows);}
    }
    public static Ranking top(PtDigestReader.Digest digest,int top){
        if(top<1 || top>100)throw new IllegalArgumentException("Top 必须在 1–100 之间");
        var sorted=digest.classes().stream().sorted(Comparator.comparing(PtDigestReader.Template::seconds)
                .reversed().thenComparing(PtDigestReader.Template::checksum)).toList();
        var imported=sorted.stream().map(PtDigestReader.Template::seconds).reduce(BigDecimal.ZERO,BigDecimal::add);
        boolean global=digest.globalSeconds()!=null && digest.globalSeconds().compareTo(imported)>=0;
        var denominator=global?digest.globalSeconds():imported;
        List<Row> rows=new ArrayList<>();
        for(var c:sorted.subList(0,Math.min(top,sorted.size()))){
            var avg=c.calls()==0?null:c.seconds().movePointRight(3).divide(BigDecimal.valueOf(c.calls()),MathContext.DECIMAL128);
            var share=denominator.signum()==0?null:c.seconds().movePointRight(2).divide(denominator,2,RoundingMode.HALF_UP);
            rows.add(new Row(rows.size()+1,c,avg,share));
        }
        return new Ranking(sorted.size(),global?"REPORT":"IMPORTED",denominator,rows);
    }
}
