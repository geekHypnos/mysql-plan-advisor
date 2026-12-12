package advisor.workload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.math.*;
import java.time.*;
import java.util.*;

/** Read-only: choosing a previous baseline file is sufficient to roll back. */
public final class WorkloadTrend {
    private WorkloadTrend(){}
    private record Stats(long n,BigDecimal seconds){
        BigDecimal mean(){return seconds.divide(BigDecimal.valueOf(n),MathContext.DECIMAL128);}
    }
    private record Window(Instant start,Instant end,Map<String,Stats> groups,String scope){}
    private static void require(boolean condition){if(!condition)throw new IllegalArgumentException("不可比较的聚合窗口");}
    private static Window parse(JsonNode root){
        require(SlowLog.VERSION.equals(root.path("version").asText()) && root.path("complete").isBoolean()
                && root.path("complete").asBoolean() && root.path("rejected").isObject() && root.path("rejected").isEmpty());
        Instant start=Instant.parse(root.path("from").asText()),end=Instant.parse(root.path("until").asText());
        String scope=root.path("scope").asText();
        require(scope.matches("[0-9A-F]{64}") && start.isBefore(end) && root.path("classes").isArray() && root.path("classes").size()<=10000);
        Map<String,Stats> groups=new TreeMap<>();long count=0;
        for(var row:root.path("classes")){
            String key=row.path("checksum").asText();
            var calls=row.path("query_count");String total=row.at("/metrics/Query_time/sum").asText();
            require(key.matches("[0-9A-F]{64}") && !groups.containsKey(key) && calls.isIntegralNumber() &&
                    calls.canConvertToLong() && calls.asLong()>0 && calls.asLong()<=Long.MAX_VALUE-count &&
                    total.matches("[0-9]{1,30}(?:[.][0-9]{1,6})?"));
            count+=calls.asLong();
            groups.put(key,new Stats(calls.asLong(),new BigDecimal(total)));
        }
        require(root.path("accepted").isIntegralNumber() && root.path("accepted").canConvertToLong() && root.path("accepted").asLong()==count);
        return new Window(start,end,groups,scope);
    }
    public static ArrayNode compare(JsonNode before,JsonNode after,int minimum,int pct){
        var a=parse(before);var b=parse(after);
        require(minimum>=1 && pct>0 && pct<=100 && a.scope.equals(b.scope) && !a.end.isAfter(b.start) &&
                Duration.between(a.start,a.end).equals(Duration.between(b.start,b.end)));
        var result=JsonNodeFactory.instance.arrayNode();
        var keys=new TreeSet<>(a.groups.keySet());keys.addAll(b.groups.keySet());
        for(String key:keys){
            Stats x=a.groups.get(key),y=b.groups.get(key);
            var row=result.addObject().put("checksum",key);
            if(x==null||y==null){row.put("status",x==null?"NEW":"NOT_OBSERVED");continue;}
            var volume=x.mean().multiply(BigDecimal.valueOf(y.n-x.n));
            var change=y.seconds.subtract(x.seconds);
            row.put("baselineCalls",x.n).put("currentCalls",y.n).put("baselineMeanMs",x.mean().movePointRight(3))
                .put("currentMeanMs",y.mean().movePointRight(3)).put("volumeSeconds",volume)
                .put("latencySeconds",change.subtract(volume)).put("changeSeconds",change);
            var base=x.seconds.multiply(BigDecimal.valueOf(y.n));
            var diff=y.seconds.multiply(BigDecimal.valueOf(x.n)).subtract(base);
            row.put("status",Math.min(x.n,y.n)<minimum?"LOW_SAMPLE":base.signum()==0?"ZERO_BASELINE":
                    diff.abs().movePointRight(2).compareTo(base.multiply(BigDecimal.valueOf(pct)))<0?"STABLE":
                            diff.signum()>0?"REGRESSION":"IMPROVEMENT");
        }
        return result;
    }
}
