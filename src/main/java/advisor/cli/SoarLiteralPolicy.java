package advisor.cli;

import com.google.re2j.Pattern;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** Reproduce the fixed CLI's comment removal and registered text callbacks, not a type proof. */
final class SoarLiteralPolicy {
    private static final Pattern COMMENTS=Pattern.compile("(\"(\"\"|[^\"])*\")|('(''|[^'])*')|(--[^\\n\\r]*)|(#.*)|(/\\*([^*]|[\\r\\n]|(\\*+([^*/]|[\\r\\n])))*\\*+/)");
    private static final Pattern MULTI=Pattern.compile("(?i)id\\s+(?:varchar|text|regexp)");
    // Only unconditional registered text callbacks belong here. AST-gated regexes remain in dispatch.
    private record TextRule(String code,List<Pattern> patterns,String advice,boolean upstreamAnchor){
        TextRule(String code,Pattern pattern,String advice,boolean upstreamAnchor){
            this(code,List.of(pattern),advice,upstreamAnchor);
        }
        Hit find(Source source){
            // The callback tries patterns in order, not in order of their position in the SQL.
            for(var pattern:patterns){
                var m=pattern.matcher(source.text());
                if(m.find())return source.span(m.start(),m.end());
            }
            return null;
        }
    }
    private static final List<TextRule> TEXT=List.of(
            new TextRule("FUN.007",Pattern.compile("(?i)create\\s+trigger\\s+"),"文本含 CREATE TRIGGER，不一定是触发器定义。",true),
            new TextRule("FUN.008",Pattern.compile("(?i)create\\s+procedure\\s+"),"文本含 CREATE PROCEDURE，不一定是过程定义。",true),
            new TextRule("FUN.009",Pattern.compile("(?i)create\\s+function\\s+"),"文本含 CREATE FUNCTION，不一定是函数定义。",true),
            new TextRule("TBL.006",List.of(Pattern.compile("(?i)create\\s+view\\s+"),Pattern.compile("(?i)replace\\s+view\\s+")),
                    "文本含 CREATE VIEW 或 REPLACE VIEW，不一定是视图定义。",true),
            new TextRule("TBL.007",Pattern.compile("(?i)create\\s+temporary\\s+table\\s+"),"文本含 CREATE TEMPORARY TABLE，不一定是临时表定义。",true),
            new TextRule("LIT.001",Pattern.compile("['\"]\\d{1,3}(?:\\.\\d{1,3}){3}"),"引号后出现类似 IPv4 的文本；这不证明地址有效或列实际存储 IP。",true),
            new TextRule("STA.001",Pattern.compile("!="),"原文包含 !=；文本命中不一定是比较表达式。",true),
            new TextRule("FUN.003",Pattern.compile("\\|\\|"),"原文包含 ||；仅凭文本不能判断它是运算符或推断会话模式。",true),
            new TextRule("ALI.002",Pattern.compile("(?i)\\*\\s+as\\b"),"原文包含星号后接 AS 的文本；它不一定是投影别名。",false),
            new TextRule("COL.011",Pattern.compile("(?i)\\s+null\\s+"),"原文包含两侧有空白的 NULL；它不一定是实际的空值。",true));
    private static final Map<String,Pattern> ANCHORS=Map.of(
            "KEY.003",Pattern.compile("(?i)\\s+references\\s+"),"ALT.003",Pattern.compile("(?i)drop\\s+column"));
    private static final Pattern CREATE_UNIQUE=Pattern.compile("(?i)create\\s+unique\\s");
    private static final Pattern ADD_UNIQUE=Pattern.compile("(?i)add\\s+unique\\s");
    // Upstream regexp evidence, not necessarily the AST node (a literal can match first).
    // Keep the native evidence and map into the original UTF-16 coordinates, not Go byte indices.
    static void addAnchors(ArrayNode findings,Source source){
        Map<String,Optional<Hit>> cache=new HashMap<>();
        for(var finding:findings){
            var code=finding.path("code").asText();
            var pattern=code.equals("KEY.009")?(source.text().stripLeading().regionMatches(true,0,"create",0,6)
                    ?CREATE_UNIQUE:ADD_UNIQUE):ANCHORS.get(code);
            if(pattern==null)continue;
            var span=cache.computeIfAbsent(code,unused->{
                var match=pattern.matcher(source.text());
                return match.find()?Optional.of(source.span(match.start(),match.end())):Optional.empty();
            });
            span.ifPresent(hit->((ObjectNode)finding).withArray("locations").addObject().put("source","example.query")
                    .put("metric","fixed_callback_text_anchor").putObject("span").put("start",hit.start()).put("end",hit.end()));
        }
    }
    record Hit(int start,int end){}
    record Source(String text,int[] offsets){
        Hit span(int start,int end){return new Hit(offsets[start],offsets[end-1]+1);}
    }
    static Source source(String sql){
        var clean=new StringBuilder(sql.length());var offset=new int[sql.length()];int pos=0;
        var comments=COMMENTS.matcher(sql);
        while(comments.find()){
            char c=sql.charAt(comments.start());
            if(c=='\''||c=='"'||sql.startsWith("/*!",comments.start()))continue;
            while(pos<comments.start()){offset[clean.length()]=pos;clean.append(sql.charAt(pos++));}
            pos=comments.end();
        }
        while(pos<sql.length()){offset[clean.length()]=pos;clean.append(sql.charAt(pos++));}
        return new Source(clean.toString(),offset);
    }
    static Hit match(String sql){
        var source=source(sql);var m=MULTI.matcher(source.text());return m.find()?source.span(m.start(),m.end()):null;
    }
    private static final List<Pattern> DATE_FORMS=List.of(
            Pattern.compile(".\\d{4}\\s*-\\s*\\d{1,2}\\s*-\\s*\\d{1,2}\\b"),
            Pattern.compile(".\\d{2}\\s*-\\s*\\d{1,2}\\s*-\\s*\\d{1,2}\\b"));
    private static final Pattern DATE_EXCLUDED_PREFIX=Pattern.compile("^['\"\\w-]");
    private static Hit dateMatch(Source source){
        for(var form:DATE_FORMS){
            var matcher=form.matcher(source.text());
            while(matcher.find())if(!DATE_EXCLUDED_PREFIX.matcher(matcher.group()).find())
                return source.span(matcher.start(),matcher.end());
        }
        return null;
    }
    private static void applyTextRules(ArrayNode active,ArrayNode suppressed,Source source){
        for(var rule:TEXT){
            Hit hit=rule.find(source);
            boolean present=false;
            for(int i=0;i<active.size();){
                var row=(ObjectNode)active.get(i);
                if(!rule.code().equals(row.path("code").asText())){i++;continue;}
                if(hit==null){
                    suppressed.addObject().put("reason","FIXED_TEXT_CALLBACK_NOT_MATCHED").set("finding",active.remove(i));
                    continue;
                }
                present=true;addTextLocation(row,rule,hit);i++;
            }
            if(hit!=null && !present){
                var row=active.addObject().put("code",rule.code()).put("basis","FIXED_TEXT_CALLBACK").put("advice",rule.advice());
                addTextLocation(row,rule,hit); // severity comes from the shared fixed-version registry
            }
        }
    }
    private static void addTextLocation(ObjectNode row,TextRule rule,Hit hit){
        row.withArray("locations").addObject().put("source","example.query")
                .put("metric",rule.upstreamAnchor()?"fixed_callback_text_anchor":"fixed_text_match")
                .putObject("span").put("start",hit.start()).put("end",hit.end());
    }
    static void prepare(ObjectNode item,String sql){
        var raw=item.withArray("findings");var active=item.putArray("findings");var suppressed=item.withArray("suppressedFindings");
        var source=source(sql);
        var date=dateMatch(source);
        for(var old:raw){
            var code=old.path("code").asText();
            if(code.equals("LIT.002") && date==null)
                suppressed.addObject().put("reason","FIXED_TEXT_CALLBACK_NOT_MATCHED").set("finding",old);
            else if(code.equals("TBL.008")||code.equals("LIT.003")||code.equals("LIT.004"))
                suppressed.addObject().put("reason",!code.equals("LIT.003")?"UPSTREAM_DIRECT_ONLY":"REPLACED_BY_FIXED_TEXT_CALLBACK").set("finding",old);
            else {
                if(old.at("/locations/0/metric").asText().equals("fixed_literal_callback"))
                    ((ObjectNode)old).put("basis","FIXED_LITERAL_CALLBACK").put("severity","L4");
                if(old.at("/locations/0/metric").asText().equals("fixed_group_alias_text"))
                    ((ObjectNode)old).put("basis","FIXED_ALIAS_TEXT_NOT_COLUMN_BINDING");
                active.add(old);
            }
        }
        FixedDdlDispatch.apply(item,source.text());
        FixedDialectPolicy.apply(item,source);
        applyTextRules(active,suppressed,source);
        if(date!=null && !active.findValuesAsText("code").contains("LIT.002")){
            var f=active.addObject().put("code","LIT.002").put("severity","L4").put("basis","FIXED_TEXT_CALLBACK")
                    .put("advice","原文包含固定规则识别的日期形态；仅凭文本不能判断它是否参与减法。");
            f.putArray("locations").addObject().put("source","example.query").put("metric","fixed_text_match")
                    .putObject("span").put("start",date.start()).put("end",date.end());
        }
        addAnchors(active,source);
        var m=MULTI.matcher(source.text());
        if(m.find()){
            var hit=source.span(m.start(),m.end());
            var f=active.addObject().put("code","LIT.003").put("severity","L3").put("basis","FIXED_TEXT_CALLBACK")
                    .put("advice","固定规则匹配到 ID 后的文本类型或 REGEXP；仅是文本线索，不证明实际列类型。");
            f.putArray("locations").addObject().put("source","example.query").put("metric","fixed_text_match").putObject("span")
                    .put("start",hit.start).put("end",hit.end);
        }
        if(!active.isEmpty() && item.at("/diagnosis/reasonCode").asText().equals("NO_STATIC_FINDING"))
            ((ObjectNode)item.get("diagnosis")).put("reasonCode","STATIC_FINDINGS").put("explanation","固定版文本审核命中；不是实际扫描证据。");
    }
}
