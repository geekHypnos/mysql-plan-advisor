package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.re2j.Pattern;
import java.util.*;

/** The filtered COUNT callback reads raw SELECT text; the other two inspect normalized text. */
final class FixedAggregatePolicy {
    private static final Pattern RAW_COUNT=Pattern.compile("(?i)count\\(\\s*[*0-9a-z_`]*\\s*\\)");
    private static final Pattern COUNT=Pattern.compile("(?i)count\\(\\s*[0-9a-z?]*\\s*\\)");
    private static final Pattern SUM=Pattern.compile("(?i)sum\\(\\s*[0-9a-z?]*\\s*\\)");
    private static final Pattern WRAPPED=Pattern.compile("(?i)isnull\\(sum\\(\\s*[0-9a-z?]*\\s*\\)\\)");
    private static final Pattern NUMBER=Pattern.compile("(?i)(?:0x[0-9a-f]+|(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:e[+-]?[0-9]+)?)");

    // Projection for these two callbacks only, not a digest to rank or publish. Mask
    // normalized-away text with spaces to retain UTF-16 offsets through both projections.
    private static String aggregateText(String src,List<FixedDialectPolicy.Part> t){
        if(t.getFirst().is("CALL")||t.getFirst().is("USE"))return "";
        char[] text=src.toCharArray();
        for(int i=0;i<t.size();i++){
            var p=t.get(i);String word=p.text();
            if((p.is("IN")||p.is("VALUES")||p.is("VALUE")) && i+1<t.size()&&t.get(i+1).is("(")){
                int start=t.get(i+1).begin();
                do{
                    int depth=0;
                    do{
                        var token=t.get(++i);
                        if(token.is("("))depth++;
                        else if(token.is(")"))depth--;
                    }while(depth>0 && i+1<t.size());
                    if(depth!=0)return "";
                    if(i+2>=t.size() || !t.get(i+1).is(",") || !t.get(i+2).is("("))break;
                    i++;
                }while(true);
                Arrays.fill(text,start,t.get(i).end(),' ');text[start]='~';continue;
            }
            if(word.startsWith("'") || word.startsWith("\"") || NUMBER.matcher(word).matches()){
                int start=p.begin();
                if(i>1 && NUMBER.matcher(word).matches()){
                    var sign=t.get(i-1);
                    if((sign.is("-")||sign.is("+"))&&sign.end()==start&&t.get(i-2).is("("))start=sign.begin();
                }
                Arrays.fill(text,start,p.end(),' ');text[start]='?';
            }
        }
        return new String(text);
    }
    static void apply(ObjectNode item,SoarLiteralPolicy.Source s,List<FixedDialectPolicy.Part> t){
        if(t.isEmpty())return;
        boolean where=false,union=false;int depth=0;
        for(var token:t){
            if(depth==0){where|=token.is("WHERE");union|=token.is("UNION");}
            if(token.is("("))depth++;else if(token.is(")"))depth--;
        }
        if(depth!=0)return;
        var raw=RAW_COUNT.matcher(s.text());
        FixedDialectPolicy.unavailable(item,Set.of("FUN.002","FUN.005","FUN.006"),"REPLACED_BY_FIXED_AGGREGATE_CALLBACK");
        if(t.getFirst().is("SELECT")&&where&&!union&&raw.find())
            add(item,"FUN.002",s.span(raw.start(),raw.end()),"FIXED_FILTERED_COUNT_TEXT");
        String normalized=aggregateText(s.text(),t);
        fingerprintHit(item,s,COUNT,COUNT,normalized,"FUN.005","FIXED_COUNT_ARGUMENT_SHAPE");
        if(!WRAPPED.matcher(normalized).find())
            fingerprintHit(item,s,SUM,WRAPPED,normalized,"FUN.006","FIXED_SUM_ARGUMENT_SHAPE");
    }
    private static void fingerprintHit(ObjectNode item,SoarLiteralPolicy.Source s,Pattern rule,Pattern anchor,
                                       String normalized,String code,String basis){
        var m=rule.matcher(normalized);
        if(!m.find())return;
        var f=add(item,code,s.span(m.start(),m.end()),basis);
        // Upstream looks up its position separately on the raw SQL (even inside a quoted literal).
        var raw=anchor.matcher(s.text());
        if(raw.find()){
            var span=s.span(raw.start(),raw.end());
            f.withArray("locations").addObject().put("source","example.query").put("metric","fixed_callback_text_anchor")
                    .putObject("span").put("start",span.start()).put("end",span.end());
        }
    }
    private static ObjectNode add(ObjectNode item,String code,SoarLiteralPolicy.Hit h,String basis){
        var f=item.withArray("findings").addObject().put("code",code).put("severity","L1").put("basis",basis)
                .put("advice","固定版聚合文本规则命中。请核对过滤、NULL 和实际执行计划，不据此替换聚合。");
        f.putArray("locations").addObject().put("source","example.query").put("metric","aggregate_spelling").putObject("span")
                .put("start",h.start()).put("end",h.end());
        return f;
    }
}
