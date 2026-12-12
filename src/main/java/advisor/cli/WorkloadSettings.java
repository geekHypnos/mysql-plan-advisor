package advisor.cli;

import advisor.core.*;
import advisor.workload.SoarBlacklist;
import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import static advisor.core.ReviewLimits.Limit.*;

/** Immutable, per invocation. Config contains data, never executable SQL, DSNs or global switches. */
record WorkloadSettings(ReviewLimits limits,DdlReviewPolicy ddl,AnalyzeOptions index,SoarBlacklist blacklist,TraditionalPlan.Options explain,TraditionalPlan.Capture capture,List<String> ignoreRules,Double minCardinality,java.math.BigInteger samplingCap){
    static final WorkloadSettings DEFAULT=new WorkloadSettings(ReviewLimits.DEFAULT,DdlReviewPolicy.DEFAULT,AnalyzeOptions.DEFAULT,SoarBlacklist.EMPTY,TraditionalPlan.Options.DEFAULT,TraditionalPlan.Capture.NONE,null,null,null);
    WorkloadSettings withFixedIndexPolicy(boolean fixed){return fixed?new WorkloadSettings(limits,ddl,index.withFixedSortPolicy(limits.get(KEY_PARTS)),blacklist,explain,capture,ignoreRules,minCardinality,samplingCap):this;}
    private static final Map<String,ReviewLimits.Limit> LIMITS=Map.ofEntries(
        Map.entry("spaghetti-query-length",FINGERPRINT_BYTES),Map.entry("max-in-count",IN_ITEMS),Map.entry("max-value-count",VALUES_ROWS),
        Map.entry("max-index-cols-count",KEY_PARTS),Map.entry("max-index-count",TABLE_KEYS),Map.entry("max-column-count",TABLE_COLUMNS),
        Map.entry("max-text-cols-count",LOB_COLUMNS),Map.entry("max-join-table-count",JOIN_TABLES),Map.entry("max-distinct-count",DISTINCT_USES),
        Map.entry("max-subquery-depth",ROOT_AND_SUBQUERIES),Map.entry("max-varchar-length",VARCHAR_CHARACTERS));
    private static int number(JsonNode n){
        if(!n.isIntegralNumber()||!n.canConvertToInt()||n.intValue()<0)throw new IllegalArgumentException();
        return n.intValue();
    }
    private static boolean flag(JsonNode root,String key){
        if(!root.has(key))return false;
        if(!root.get(key).isBoolean())throw new IllegalArgumentException();
        return root.get(key).booleanValue();
    }
    private static double decimal(JsonNode root,String key,double fallback){
        if(!root.has(key))return fallback;
        if(!root.get(key).isNumber())throw new IllegalArgumentException();
        return root.get(key).doubleValue();
    }
    private static Set<String> strings(JsonNode root,String key,Set<String> fallback){
        var n=root.get(key);if(n==null)return fallback;
        if(!n.isArray()||n.size()>256)throw new IllegalArgumentException();
        var out=new HashSet<String>();for(var v:n){if(!v.isTextual())throw new IllegalArgumentException();out.add(v.textValue());}
        return out;
    }
    private static String prefix(JsonNode root,String key,String fallback){
        var n=root.get(key);if(n==null)return fallback;
        if(!n.isTextual()||!n.textValue().matches("(?:[A-Za-z_][A-Za-z0-9_]{0,63})?"))throw new IllegalArgumentException();
        return n.textValue();
    }
    static WorkloadSettings read(Path path,Integer fingerprint)throws IOException{
        var mapper=new ObjectMapper(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        JsonNode root=mapper.createObjectNode();
        if(path!=null)try(var in=Files.newInputStream(path)){
            byte[] bytes=in.readNBytes(65537);if(bytes.length>65536)throw new IOException();
            root=mapper.readTree(bytes);if(root==null||!root.isObject())throw new IllegalArgumentException();
        }
        var vals=new EnumMap<ReviewLimits.Limit,Integer>(ReviewLimits.Limit.class);
        var other=Set.of("min-cardinality","max-total-rows","ignore-rules","allow-charsets","allow-collates","allow-engines","column-not-allow-type","index-prefix","unique-key-prefix","max-index-bytes","max-index-bytes-percolumn","blacklist","blacklist-sql","explain-warn-access-type","explain-warn-select-type","explain-warn-extra","explain-max-rows","explain-max-filtered","max-query-cost","show-warnings","show-last-query-cost");
        for(var f:root.properties()){
            var k=LIMITS.get(f.getKey());
            if(k!=null)vals.put(k,number(f.getValue()));else if(!other.contains(f.getKey()))throw new IllegalArgumentException();
        }
        if(fingerprint!=null && vals.putIfAbsent(FINGERPRINT_BYTES,fingerprint)!=null)throw new IllegalArgumentException();
        Double minimum=root.has("min-cardinality")?decimal(root,"min-cardinality",0):null;
        if(minimum!=null && (!Double.isFinite(minimum)||minimum<0||minimum>100))throw new IllegalArgumentException();
        java.math.BigInteger cap=null;
        if(root.has("max-total-rows")){
            var value=root.get("max-total-rows");
            if(!value.isIntegralNumber() || value.bigIntegerValue().signum()<0 || value.bigIntegerValue().bitLength()>64)
                throw new IllegalArgumentException();
            cap=value.bigIntegerValue();
        }
        var d=DdlReviewPolicy.DEFAULT;
        var policy=new DdlReviewPolicy(strings(root,"allow-charsets",d.allowedCharsets()),strings(root,"allow-collates",d.allowedCollations()),
                strings(root,"allow-engines",d.allowedEngines()),strings(root,"column-not-allow-type",d.discouragedColumnTypes()),
                prefix(root,"index-prefix",d.indexPrefix()),prefix(root,"unique-key-prefix",d.uniqueIndexPrefix()));
        var a=AnalyzeOptions.DEFAULT;
        var options=new AnalyzeOptions(a.minScanRows(),a.maxFilteredPercent(),a.minOffset(),
                root.has("max-index-bytes-percolumn")?number(root.get("max-index-bytes-percolumn")):a.maxIndexColumnBytes(),
                root.has("max-index-bytes")?number(root.get("max-index-bytes")):a.maxIndexBytes(),
                vals.getOrDefault(KEY_PARTS,a.maxIndexColumns()));
        var e=TraditionalPlan.Options.DEFAULT;
        var explain=new TraditionalPlan.Options(strings(root,"explain-warn-select-type",e.selectTypes()),strings(root,"explain-warn-access-type",e.accessTypes()),
                root.has("explain-max-rows")?number(root.get("explain-max-rows")):e.maxRows(),decimal(root,"explain-max-filtered",e.maxFiltered()),
                strings(root,"explain-warn-extra",e.extraHighlights()));
        var capture=new TraditionalPlan.Capture(flag(root,"show-warnings"),flag(root,"show-last-query-cost"),decimal(root,"max-query-cost",TraditionalPlan.Capture.NONE.maxQueryCost()));
        return new WorkloadSettings(new ReviewLimits(vals),policy,options,new SoarBlacklist(List.copyOf(strings(root,"blacklist",Set.of())),List.copyOf(strings(root,"blacklist-sql",Set.of()))),explain,capture,
                root.has("ignore-rules")?List.copyOf(strings(root,"ignore-rules",Set.of())):null,minimum,cap);
    }
}
