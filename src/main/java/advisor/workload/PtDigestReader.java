package advisor.workload;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.math.BigDecimal;
import java.util.*;

/** Reads a single aggregate report. Never interprets example.explain, as_select or table commands. */
public final class PtDigestReader {
    private PtDigestReader(){}
    public record Template(String checksum,String fingerprint,long calls,BigDecimal seconds,String sample,String firstSeen,String lastSeen){}
    public record Digest(List<Template> classes,BigDecimal globalSeconds){
        public Digest { classes=List.copyOf(classes); }
    }
    private static final int MAX_BYTES=8*1024*1024,MAX_CLASSES=10000,MAX_TEXT=65536;
    private static final ObjectMapper JSON=new ObjectMapper(JsonFactory.builder().streamReadConstraints(
        StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(MAX_TEXT).maxNumberLength(80).build())
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS,DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static IOException invalid(String path){return new IOException("无效的 pt-query-digest JSON："+path);}
    public static Digest read(InputStream in) throws IOException {
        byte[] data=in.readNBytes(MAX_BYTES+1);
        if(data.length>MAX_BYTES)throw invalid("$ (文件过大)");
        JsonNode root;
        try{root=JSON.readTree(data);}catch(com.fasterxml.jackson.core.JacksonException e){throw invalid("$ (语法或资源限制)");}
        if(root==null || !root.isObject() || !root.path("classes").isArray() || root.path("classes").size()>MAX_CLASSES)
            throw invalid("$.classes");
        List<Template> items=new ArrayList<>(); Set<String> ids=new HashSet<>();
        for(var c:root.path("classes")){
            String p="$.classes["+items.size()+"]";
            if(!"fingerprint".equals(c.path("attribute").textValue()))throw invalid(p+".attribute");
            String id=string(c,"checksum",p,true).toUpperCase(Locale.ROOT);
            if(!id.matches("[0-9A-F]{1,64}") || !ids.add(id))throw invalid(p+".checksum");
            String fp=string(c,"fingerprint",p,true);
            JsonNode count=c.path("query_count");long calls;
            try{
                String v=count.asText(); if(!v.matches("[0-9]{1,19}"))throw new NumberFormatException();
                calls=Long.parseLong(v);
            }catch(NumberFormatException e){throw invalid(p+".query_count");}
            BigDecimal sum=seconds(c.at("/metrics/Query_time/sum"),p+".metrics.Query_time.sum");
            if(calls==0 && sum.signum()!=0)throw invalid(p+".query_count");
            String sample=string(c.path("example"),"query",p+".example",false);
            items.add(new Template(id,fp,calls,sum,sample,timestamp(c,"ts_min",p),timestamp(c,"ts_max",p)));
        }
        JsonNode g=root.at("/global/metrics/Query_time/sum");
        return new Digest(items,g.isMissingNode() || g.isNull()?null:seconds(g,"$.global.metrics.Query_time.sum"));
    }
    private static String timestamp(JsonNode obj,String field,String path) throws IOException {
        String value=string(obj,field,path,false);
        if(value==null)return null;
        // The field is printed in public reports. Accept a timestamp, not arbitrary log text.
        try{
            java.time.format.DateTimeFormatter.ISO_DATE_TIME.parseBest(value,
                    java.time.OffsetDateTime::from,java.time.LocalDateTime::from);
            if(value.indexOf('[')>=0)throw invalid(path+"."+field);
            return value;
        }catch(java.time.format.DateTimeParseException e){throw invalid(path+"."+field);}
    }
    private static String string(JsonNode obj,String field,String path,boolean required) throws IOException {
        JsonNode n=obj.path(field);
        if(!required && (n.isNull()||n.isMissingNode()))return null;
        if(!n.isTextual() || n.textValue().length()>MAX_TEXT || n.textValue().isBlank())throw invalid(path+"."+field);
        return n.textValue();
    }
    private static BigDecimal seconds(JsonNode n,String path) throws IOException {
        if(!n.isNumber() && !n.isTextual())throw invalid(path);
        String s=n.asText();
        if(s.length()>80)throw invalid(path);
        try{
            BigDecimal v=new BigDecimal(s);
            if(v.signum()<0 || Math.abs((long)v.scale())>64 || v.precision()>64)throw invalid(path);
            return v;
        }catch(NumberFormatException e){throw invalid(path);}
    }
}
