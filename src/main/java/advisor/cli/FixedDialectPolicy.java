package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.parser.TokenMgrException;
import java.util.*;

/** Negative grammar evidence for c12ae96's vendored TiDB parser. Never treats a Java
 * parser failure as evidence of a MySQL syntax error, or uses findings for online admission. */
final class FixedDialectPolicy {
    private static final com.google.re2j.Pattern PATTERN_WORDS=com.google.re2j.Pattern.compile("(?i)\\bregexp\\b|\\bsimilar to\\b");
    private static final com.google.re2j.Pattern NULL_PREDICATE=com.google.re2j.Pattern.compile("(?i)is\\s*(not)?\\s+null\\b");
    private static void selectTextRules(ObjectNode item,SoarLiteralPolicy.Source source,List<Part> parts,Reject failure){
        unavailable(item,Set.of("ARG.006","ARG.007"),"REPLACED_BY_FIXED_SELECT_TEXT_CALLBACK");
        if(parts.isEmpty() || !parts.getFirst().is("SELECT") ||
                !item.at("/diagnosis/status").asText().equals("COMPLETED") || failure!=null)return;

        int depth=0;
        for(int i=0;i<parts.size();i++){
            var t=parts.get(i);
            if(t.is("("))depth++;
            if(t.is(")"))depth--;
            if((depth==0 && t.is("UNION")) || t.text().matches("(?i)SIMILAR\\s+TO") ||
                    (t.is("SIMILAR") && i+1<parts.size() && parts.get(i+1).is("TO")))return;
        }
        addSelectText(item,source,NULL_PREDICATE,"ARG.006","null_predicate_text",
                "固定版在 SELECT 文本中识别到空值判断字样；不证明存在这样的过滤条件。");
        addSelectText(item,source,PATTERN_WORDS,"ARG.007","pattern_text",
                "固定版在 SELECT 文本中识别到模式匹配词；可能只是字面量或标识符，不代表执行了正则表达式。");
    }
    private static void addSelectText(ObjectNode item,SoarLiteralPolicy.Source source,com.google.re2j.Pattern pattern,
                                      String code,String metric,String advice){
        var match=pattern.matcher(source.text());
        if(!match.find())return;
        var span=source.span(match.start(),match.end());
        var f=item.withArray("findings").addObject().put("code",code).put("basis","FIXED_PATTERN_TEXT").put("advice",advice);
        f.putArray("locations").addObject().put("source","example.query").put("metric",metric)
                .putObject("span").put("start",span.start()).put("end",span.end());
    }
    private static void quotedSpaces(ObjectNode item,SoarLiteralPolicy.Source source,List<Part> parts){
        unavailable(item,Set.of("ARG.009"),"REPLACED_BY_FIXED_QUOTE_TOKEN");
        for(var t:parts){
            String v=t.text();char q=v.charAt(0);
            if((q!='\'' && q!='"') || v.length()<2 || v.charAt(v.length()-1)!=q)continue;
            if(t.begin()>0){
                char prev=source.text().charAt(t.begin()-1);
                if(Character.isLetterOrDigit(prev) || prev=='_' || prev=='@' || prev==':')continue;
            }
            // The fixed tokenizer closes a token at the first unescaped quote. Doubled
            // quotes can therefore yield two tokens inside a single MySQL literal.
            for(int start=0,end=1;end<v.length();end++){
                if(v.charAt(end)=='\\'){end++;continue;}
                if(v.charAt(end)!=q)continue;
                if(end>start+1 && (v.charAt(start+1)==' ' || v.charAt(end-1)==' ')){
                    var span=source.span(t.begin()+start,t.begin()+end+1);
                    var f=item.withArray("findings").addObject().put("code","ARG.009").put("basis","FIXED_QUOTE_TOKEN")
                            .put("advice","固定版词法规则在引号边界发现 ASCII 空格；不表示应修改数据或自动去除空格。");
                    f.putArray("locations").addObject().put("source","example.query").put("metric","quote_token_space")
                            .putObject("span").put("start",span.start()).put("end",span.end());
                    return;
                }
                start=end+1;
                if(start>=v.length() || v.charAt(start)!=q)break;
                end=start;
            }
        }
    }
    // JSqlParser 5.2 rejects DELETE t FROM t USE INDEX(ix). Confirm the exact
    // hint tokens and reparse the unchanged prefix/suffix without the hint;
    // this fallback supplies static evidence only and never executes repaired SQL.
    private static void deleteIndexHint(ObjectNode item,SoarLiteralPolicy.Source source,List<Part> t){
        if(t.size()<9 || !t.get(0).is("DELETE") || !identifier(t.get(1).text()) || !t.get(2).is("FROM") ||
                !t.get(3).text().equals(t.get(1).text()) || !Set.of("USE","IGNORE","FORCE").contains(t.get(4).text().toUpperCase(Locale.ROOT)) ||
                !t.get(5).is("INDEX") || !t.get(6).is("("))return;
        int i=7;
        while(i<t.size() && (identifier(t.get(i).text()) || t.get(i).is("PRIMARY"))){
            if(++i>=t.size())return;
            if(t.get(i).is(")"))break;
            if(!t.get(i++).is(","))return;
        }
        if(i<=7 || i>=t.size() || !t.get(i).is(")") || t.get(i-1).is(","))return;
        int start=t.get(4).begin(),end=t.get(i).end();
        try{
            if(!(CCJSqlParserUtil.parse(source.text().substring(0,start)+" "+source.text().substring(end))
                    instanceof net.sf.jsqlparser.statement.delete.Delete))return;
        }catch(net.sf.jsqlparser.JSQLParserException|TokenMgrException bad){return;}
        var span=source.span(start,end);
        var f=item.withArray("findings").addObject().put("code","ARG.010").put("basis","FIXED_DELETE_INDEX_HINT")
                .put("advice","显式指定索引列表；请核对有无提示时的计划，不自动删除提示。");
        f.putArray("locations").addObject().put("source","example.query").put("metric","index_hint")
                .putObject("span").put("start",span.start()).put("end",span.end());
    }
    // Fixed Vitess accepts the two-argument LIMIT on writes. JSqlParser's
    // UPDATE/DELETE grammar accepts only the row count. Verify the statement
    // with that count, and report only the original offset; never execute it.
    private static void writeOffset(ObjectNode item,SoarLiteralPolicy.Source source,List<Part> t){
        int n=t.size();
        if(n<7 || !(t.getFirst().is("UPDATE") || t.getFirst().is("DELETE")) || !t.get(n-4).is("LIMIT"))return;
        boolean comma=t.get(n-2).is(",");
        if(!comma && !t.get(n-2).is("OFFSET"))return;
        var offset=t.get(comma?n-3:n-1);var count=t.get(comma?n-1:n-3);
        String raw=offset.text();
        var quoted=advisor.core.FixedVitessWords.stringValue(raw);
        if(quoted!=null)raw=quoted;
        if(!raw.matches("[+-]?[0-9]+") || !(count.text().matches("[0-9]+") || count.is("?")))return;
        for(var f:item.withArray("findings"))if(f.path("code").asText().equals("CLA.003"))return;
        try{
            if(Long.parseLong(raw)<=1000)return;
            var parsed=CCJSqlParserUtil.parse(source.text().substring(0,t.get(n-4).end())+" "+count.text());
            if(!(parsed instanceof net.sf.jsqlparser.statement.update.Update || parsed instanceof net.sf.jsqlparser.statement.delete.Delete))return;
        }catch(NumberFormatException|net.sf.jsqlparser.JSQLParserException|TokenMgrException bad){return;}
        var span=source.span(offset.begin(),offset.end());
        var f=item.withArray("findings").addObject().put("code","CLA.003").put("basis","FIXED_WRITE_LIMIT_OFFSET")
                .put("advice","固定版写语句分页偏移超过 1000；不表示目标 MySQL 接受此语法，也不会执行该语句。");
        f.putArray("locations").addObject().put("source","example.query").put("metric","limit_offset").putObject("span")
                .put("start",span.start()).put("end",span.end());
    }
    private static void foundRows(ObjectNode item,SoarLiteralPolicy.Source source,List<Part> parts){
        unavailable(item,Set.of("KWR.001"),"REPLACED_BY_FIXED_VITESS_TOKEN");
        final String key="sql_calc_found_rows";
        for(var t:parts){
            var raw=t.text();int begin=t.begin();
            boolean match=t.is(key);
            if(match && begin>0 && "@:".indexOf(source.text().charAt(begin-1))>=0)continue;
            if(!match){
                if(raw.length()<key.length()+2)continue;
                if(raw.regionMatches(true,0,"N'",0,2)){raw=raw.substring(1);begin++;}
                match=raw.equals("`"+key+"`") || key.equals(advisor.core.FixedVitessWords.stringValue(raw));
            }
            if(!match)continue;
            var span=source.span(begin,t.end());
            var hit=item.withArray("findings").addObject().put("code","KWR.001").put("basis","FIXED_TOKEN_VALUE")
                    .put("advice","固定版分词值命中；若是字面量或标识符，不代表查询请求了未分页行数。");
            hit.putArray("locations").addObject().put("source","example.query").put("metric","found_rows_token")
                    .putObject("span").put("start",span.start()).put("end",span.end());
            return;
        }
    }
    private static boolean identifier(String word){
        return word.startsWith("`")&&word.endsWith("`")||word.matches("[a-zA-Z_@][a-zA-Z_@0-9]*")&&!advisor.core.FixedVitessWords.keyword(word);
    }
    private static void aliases(ObjectNode item,SoarLiteralPolicy.Source source,List<Part> parts){
        if(parts.isEmpty()||!parts.getFirst().is("SELECT"))return;
        unavailable(item,Set.of("ALI.001"),"REPLACED_BY_FIXED_ADJACENT_IDENTIFIERS");
        for(int i=1;i<parts.size();i++)if(identifier(parts.get(i-1).text)&&identifier(parts.get(i).text)){
            var previous=parts.get(i-1);var current=parts.get(i);
            // JSqlParser splits @x into adjacent @ and x. Vitess scans a single ID.
            if(previous.end==current.begin && previous.text.endsWith("@"))continue;
            var span=source.span(previous.begin,current.end);
            var hit=item.withArray("findings").addObject().put("code","ALI.001").put("severity","L0").put("basis","FIXED_VITESS_ID_PAIR")
                    .put("advice","固定版词法检查发现两个相邻标识符；请核对别名，不据此判定列归属。");
            hit.putArray("locations").addObject().put("source","example.query").put("metric","adjacent_id_tokens")
                    .putObject("span").put("start",span.start()).put("end",span.end());
            break;
        }
    }
    record Part(String text,int begin,int end){
        boolean is(String word){return text.equalsIgnoreCase(word);}
    }
    private record Reject(int index,String feature){}
    static void apply(ObjectNode item,SoarLiteralPolicy.Source source){
        for(var f:item.withArray("findings")){
            var metric=f.at("/locations/0/metric").asText();
            if(f.path("code").asText().equals("ERR.000") && (metric.startsWith("fixed_write_syntax_") || metric.startsWith("fixed_select_syntax_")))
                ((ObjectNode)f).put("severity","L8").put("basis","FIXED_PARSER_GRAMMAR")
                        .put("grammarFeature",metric.substring(metric.indexOf("_syntax_")+8)).put("observedServerError",false);
        }
        for(var f:item.withArray("findings"))if(f.at("/locations/0/metric").asText().equals("ungrouped_equality_chain")){
            unavailable(item,Set.of("COL.001","SEC.003","ARG.008","FUN.001"),"VITESS_UNGROUPED_EQUALITY_CHAIN");break;
        }
        String sql=source.text();
        // A non-ASCII bare word cannot start a statement in the fixed grammar.
        // Stop before punctuation that the Java lexer cannot necessarily tokenize.
        int start=0;
        while(start<sql.length() && Character.isWhitespace(sql.charAt(start)))start++;
        if(start<sql.length() && sql.codePointAt(start)>127 && Character.isUnicodeIdentifierStart(sql.codePointAt(start))
                && !sql.contains(";") && !sql.contains("/*!")){
            int end=start;
            while(end<sql.length() && Character.isUnicodeIdentifierPart(sql.codePointAt(end)))
                end+=Character.charCount(sql.codePointAt(end));
            var span=source.span(start,end);
            if(!item.withArray("findings").findValuesAsText("code").contains("KWR.004")){
                var f=item.withArray("findings").addObject().put("code","KWR.004").put("basis","FIXED_TOKEN_VALUE")
                        .put("advice","首个未加引号的词包含多字节字符；无法据此识别业务表或列。");
                f.putArray("locations").addObject().put("source","example.query").put("metric","non_ascii_word")
                        .putObject("span").put("start",span.start()).put("end",span.end());
            }
            grammarError(item,span,"UNSUPPORTED_STATEMENT_START");
            return;
        }
        int marker=sql.indexOf("/*!");
        var parts=new ArrayList<Part>();
        try{
            var lexer=CCJSqlParserUtil.newParser(sql);boolean ended=false;
            for(Token t=lexer.getNextToken();t.kind!=0;t=lexer.getNextToken()){
                if(ended)return;
                if(t.image.equals(";")){ended=true;continue;}
                int a=t.absoluteBegin-1,b=t.absoluteEnd-1;
                if(a<0||a>=b||b>sql.length()||!sql.substring(a,b).equals(t.image))return;
                if(marker>=0 && marker<b){
                    // Only a marker entirely inside a quoted token is inert. Lexer gaps can
                    // contain a skipped version-dependent comment, including after the last token.
                    if(marker<=a || "'\"`".indexOf(t.image.charAt(0))<0)return;
                    marker=sql.indexOf("/*!",b);
                }
                if(t.image.startsWith("`")){
                    // Adjacent backtick tokens encode a single identifier in MySQL.
                    while(lexer.getToken(1).absoluteBegin-1==b && lexer.getToken(1).image.startsWith("`")){
                        var next=lexer.getNextToken();
                        if(!sql.startsWith(next.image,b) || next.absoluteEnd-1!=b+next.image.length())return;
                        b=next.absoluteEnd-1;
                    }
                    parts.add(new Part(sql.substring(a,b),a,b));
                }else parts.add(new Part(t.image,a,b));
            }
        }catch(TokenMgrException|IllegalArgumentException unknown){return;}
        if(marker>=0)return;
        if(parts.size()>1 && parts.getFirst().is("DROP") && (parts.get(1).is("INDEX")||parts.get(1).is("STATS")))
            unavailable(item,Set.of("SEC.003"),"FIXED_DROP_NOT_A_DATA_DROP");
        deleteIndexHint(item,source,parts);
        writeOffset(item,source,parts);
        foundRows(item,source,parts);
        quotedSpaces(item,source,parts);
        var reason=reject(parts);
        selectTextRules(item,source,parts,reason);
        FixedAggregatePolicy.apply(item,source,parts);
        if(!parts.isEmpty()&&parts.getFirst().is("SELECT")&&parts.stream().anyMatch(t->
                t.text.codePoints().anyMatch(ch->ch>127)&&t.text.codePoints().allMatch(ch->Character.isUnicodeIdentifierPart(ch)||ch=='$'))){
            // Vitess token.go accepts ASCII letters only outside quotes. The TiDB
            // parser and raw-token callbacks may still succeed; do not synthesize ERR.000.
            unavailable(item,Set.of("CLA.001","RES.002","COL.001","JOI.002","ARG.008","RES.001"),"VITESS_NONASCII_UNQUOTED_IDENTIFIER");
        }
        aliases(item,source,parts);
        // The fixed Vitess and TiDB parsers differ: ALL in an aggregate hides
        // Vitess tree callbacks, whereas whitespace before the '(' can fail TiDB only.
        if(!parts.isEmpty()&&parts.getFirst().is("SELECT"))for(int i=1;i+2<parts.size();i++){
            var name=parts.get(i);var open=parts.get(i+1);
            if(!(name.is("COUNT")||name.is("SUM"))||!open.is("("))continue;
            if(parts.get(i+2).is("ALL"))
                unavailable(item,Set.of("CLA.001","ARG.008","COL.001","ARG.006","ARG.007","RES.002","FUN.001"),"FIXED_VITESS_AGGREGATE_ALL");
            if(name.end()<open.begin() && !item.withArray("findings").findValuesAsText("code").contains("ERR.000")){
                grammarError(item,source.span(open.begin(),open.end()),"SPACED_AGGREGATE_NAME");
            }
        }
        if(reason==null)return;
        switch(reason.feature){
            case "COMMA_IN_WHERE","UNALIASED_DERIVED_TABLE","TABLE_EXPRESSION_EQUALITY","RESERVED_TABLE_TARGET" ->
                unavailable(item,Set.of("CLA.001","CLA.002","CLA.003","CLA.004","CLA.005","CLA.006","CLA.007",
                        "CLA.008","CLA.009","CLA.010","CLA.014","CLA.015","COL.001","RES.002","JOI.001","JOI.002","JOI.006",
                        "SUB.001","SUB.004","ARG.001","ARG.002","ARG.004","ARG.005","ARG.006","ARG.007","ARG.008",
                        "SEC.003"),"FIXED_TABLE_REFERENCE_NOT_PARSED");
            case "PARTIAL_TABLE_SPEC","NAMED_CHECK_CONSTRAINT","INLINE_PRIMARY_KEY_LIST","INCOMPLETE_COLUMN_LIST" -> {
                boolean partial=reason.feature.equals("PARTIAL_TABLE_SPEC");
                if(partial)unavailable(item,Set.of("CLA.011","KEY.001","KEY.007"),"FIXED_PARTIAL_TABLE_SPEC");
                else unavailable(item,Set.of("CLA.011","KEY.001","KEY.007","COL.004","COL.005","TBL.002"),"FIXED_COLUMN_LIST_NOT_PARSED");
                // The fixed Vitess partial DDL still runs RuleNoOSCKey against text.
                if(!FixedDdlDispatch.hasKeyText(sql) && !item.withArray("findings").findValuesAsText("code").contains("KEY.002")){
                    int index=createTarget(parts);
                    if(parts.get(index+1).is("."))index+=2;
                    var target=parts.get(index);
                    var at=source.span(target.begin,target.end);
                    var f=item.withArray("findings").addObject().put("code","KEY.002").put("basis","FIXED_CREATE_TEXT_CALLBACK")
                            .put("advice","建表片段中未匹配主键或唯一键文本；定义不完整，不能断定实际缺键。");
                    f.putArray("locations").addObject().put("source","example.query").put("metric","partial_create_target")
                            .putObject("span").put("start",at.start()).put("end",at.end());
                }
                if(partial)return; // TiDB still parses the constraints; no ERR.000.
            }
            case "SELECT_INTO","WILDCARD_ALIAS" -> unavailable(item,Set.of("CLA.001","COL.001","RES.002"),"VITESS_SELECT_NOT_PARSED");
            case "CREATE_RESERVED_DUAL" -> unavailable(item,Set.of("COL.004","COL.005","TBL.002"),"FIXED_CREATE_TARGET_NOT_PARSED");
            case "TEMPORARY_TABLE_DDL" -> unavailable(item,Set.of("CLA.011","KEY.007","KEY.002","COL.004","COL.005","TBL.002","TBL.003","KWR.002","SEC.003"),"FIXED_TEMPORARY_DDL_NOT_PARSED");
            default -> {}
        }
        var part=parts.get(reason.index);var span=source.span(part.begin,part.end);
        grammarError(item,span,reason.feature);
    }
    private static void grammarError(ObjectNode item,SoarLiteralPolicy.Hit span,String feature){
        var row=item.withArray("findings").addObject().put("code","ERR.000").put("severity","L8")
                .put("basis","FIXED_PARSER_GRAMMAR").put("grammarFeature",feature).put("observedServerError",false)
                .put("advice","固定版 SOAR 内置解析器不接受此语法；这不是服务端报错，不能据此认定目标 MySQL 拒绝该语句。");
        row.putArray("locations").addObject().put("source","example.query").put("metric","fixed_grammar_token")
                .putObject("span").put("start",span.start()).put("end",span.end());
        if(item.at("/diagnosis/reasonCode").asText().equals("NO_STATIC_FINDING"))
            ((ObjectNode)item.get("diagnosis")).put("reasonCode","STATIC_FINDINGS").put("explanation","固定版离线解析器存在语法限制；未由此判定真库语法有误。");
        else if(item.at("/diagnosis/reasonCode").asText().equals("UNSUPPORTED_SAMPLE_SHAPE"))
            ((ObjectNode)item.get("diagnosis")).put("status","PARTIAL").put("reasonCode","FIXED_GRAMMAR_FINDING")
                    .put("explanation","已定位固定版解析器不支持的语法；其他语义规则未完成审核。");
    }
    static void unavailable(ObjectNode item,Set<String> codes,String reason){
        var rows=item.withArray("findings");var suppressed=item.withArray("suppressedFindings");
        for(int i=0;i<rows.size();){
            if(codes.contains(rows.get(i).path("code").asText()))suppressed.addObject().put("reason",reason).set("finding",rows.remove(i));
            else i++;
        }
    }
    private static boolean unqualifiedDual(List<Part> tokens,int i){
        return tokens.get(i).is("dual") && (i+1==tokens.size()||!tokens.get(i+1).is("."));
    }
    private static int createTarget(List<Part> t){
        return t.size()>4 && t.get(2).is("IF") && t.get(3).is("NOT") && t.get(4).is("EXISTS")?5:2;
    }
    private static Reject columnList(List<Part> t,int target){
        int open=target+1;
        if(open<t.size() && t.get(open).is("."))open+=2;
        if(open>=t.size() || !t.get(open).is("("))return null;
        int depth=1, first=open+1;boolean partial=false;
        for(int i=first;i<t.size() && depth>0;i++){
            var part=t.get(i);
            if(depth==1 && i+1<t.size()){
                if(part.is("CHECK") && t.get(i+1).is("(")){
                    if(t.get(first).is("CONSTRAINT"))return new Reject(i,"NAMED_CHECK_CONSTRAINT");
                    partial=true;
                }
                if(t.get(first).is("CONSTRAINT") && (part.is("PRIMARY") || part.is("UNIQUE")))partial=true;
                if(i==first && part.is("PRIMARY") && t.get(i+1).is("KEY") && i+2<t.size() && !t.get(i+2).is("("))
                    partial=true;
            }
            if(depth==1 && part.is("..."))return new Reject(i,"INCOMPLETE_COLUMN_LIST");
            if(depth==1 && i+2<t.size()){
                if(i>=first+2 && !t.get(first).is("CONSTRAINT") && part.is("PRIMARY")
                        && t.get(i+1).is("KEY") && t.get(i+2).is("("))
                    return new Reject(i+2,"INLINE_PRIMARY_KEY_LIST");
            }
            if(part.is("("))depth++;
            else if(part.is(")"))depth--;
            else if(depth==1 && part.is(","))first=i+1;
        }
        return partial && depth==0?new Reject(open,"PARTIAL_TABLE_SPEC"):null;
    }
    private static final Set<String> FROM_END=Set.of("WHERE","GROUP","HAVING","ORDER","LIMIT","UNION","FOR","LOCK","INTO");
    private static final Set<String> NOT_ALIAS=Set.of("ON","USING","JOIN","LEFT","RIGHT","INNER","OUTER","CROSS","NATURAL","STRAIGHT_JOIN",",",")");
    // Track FROM at each SELECT depth. A comma in a function call, a scalar
    // subquery and a parenthesized join are not starts of derived SELECTs.
    private static Reject tableReferences(List<Part> t){
        var from=new BitSet();var where=new BitSet();var derived=new BitSet();var select=new BitSet();
        int depth=0;
        for(int i=0;i<t.size();i++){
            var part=t.get(i);
            if(part.is(")")){
                if(depth==0)return null;
                if(derived.get(depth)){
                    String next=i+1<t.size()?t.get(i+1).text.toUpperCase(Locale.ROOT):"";
                    if(next.isEmpty() || FROM_END.contains(next) || NOT_ALIAS.contains(next))
                        return new Reject(i,"UNALIASED_DERIVED_TABLE");
                }
                derived.clear(depth);from.clear(depth);where.clear(depth);select.clear(depth);depth--;
                continue;
            }
            if(part.is("SELECT"))select.set(depth);
            if(select.get(depth) && part.is("FROM"))from.set(depth);
            if(select.get(depth) && FROM_END.contains(part.text.toUpperCase(Locale.ROOT))){
                from.clear(depth);
                where.set(depth,part.is("WHERE"));
            }
            if(where.get(depth) && part.is(","))return new Reject(i,"COMMA_IN_WHERE");
            boolean target=i>0 && from.get(depth) && (t.get(i-1).is("FROM") || t.get(i-1).is("JOIN") || t.get(i-1).is(","));
            if(target && part.is("TABLE") && (i+1==t.size() || !t.get(i+1).is(".")))
                return new Reject(i,"RESERVED_TABLE_TARGET");
            if(target && i+3<t.size() && identifier(part.text) && t.get(i+1).is(".")
                    && identifier(t.get(i+2).text) && t.get(i+3).is("="))
                return new Reject(i+3,"TABLE_EXPRESSION_EQUALITY");
            if(part.is("(")){
                depth++;
                if(target && i+1<t.size() && t.get(i+1).is("SELECT"))derived.set(depth);
            }
        }
        return null;
    }
    private static Reject reject(List<Part> t){
        if(t.size()<2)return null;var verb=t.getFirst();var next=t.get(1);
        if(Set.of("CALL","SIGNAL","HANDLER","XA","STREAM").contains(verb.text().toUpperCase(Locale.ROOT)))
            return new Reject(0,"UNSUPPORTED_STATEMENT_FAMILY");
        if((verb.is("REPAIR")||verb.is("OPTIMIZE")) && next.is("TABLE"))
            return new Reject(0,"UNSUPPORTED_TABLE_MAINTENANCE");
        if(verb.is("ALTER")&&(next.is("VIEW")||next.is("VSCHEMA")) ||
                (verb.is("CREATE")||verb.is("ALTER"))&&next.is("EVENT"))
            return new Reject(1,"UNSUPPORTED_OBJECT_DDL");
        if(verb.is("CREATE") && (next.is("FULLTEXT")||next.is("SPATIAL")) && t.size()>2 && t.get(2).is("INDEX"))
            return new Reject(1,"UNSUPPORTED_STANDALONE_INDEX_KIND");
        if(verb.is("ALTER")&&next.is("TABLE")){
            int i=3;
            if(i+1<t.size()&&t.get(i).is("."))i+=2; // qualified target
            int depth=0;boolean clause=true;
            for(;i<t.size();i++){
                var part=t.get(i);
                if(clause){
                    if(part.is("RENAME")&&i+1<t.size()&&t.get(i+1).is("COLUMN"))return new Reject(i+1,"ALTER_RENAME_COLUMN");
                    if(part.is("DROP")&&i+3<t.size()&&(t.get(i+1).is("INDEX")||t.get(i+1).is("KEY"))
                            &&t.get(i+3).is("("))return new Reject(i+3,"ALTER_DROP_INDEX_COLUMN_LIST");
                }
                if(part.is("("))depth++;
                else if(part.is(")"))depth--;
                clause=depth==0 && part.is(",");
            }
        }
        if(verb.is("CREATE") && next.is("TABLE")){
            int target=createTarget(t);
            if(target<t.size() && unqualifiedDual(t,target))return new Reject(target,"CREATE_RESERVED_DUAL");
            return columnList(t,target);
        }
        if(verb.is("ANALYZE")&&next.is("TABLE")){
            int i=2;
            while(i<t.size()){
                if(unqualifiedDual(t,i))return new Reject(i,"RESERVED_UNQUALIFIED_TABLE_NAME");
                i++;
                if(i<t.size()&&t.get(i).is("."))i+=2;
                if(i>=t.size()||!t.get(i++).is(","))break;
            }
        }
        if(verb.is("DROP")&&next.is("INDEX")&&t.size()>4&&t.get(3).is("ON")&&unqualifiedDual(t,4))
            return new Reject(4,"RESERVED_UNQUALIFIED_TABLE_NAME");
        if((verb.is("CREATE")||verb.is("DROP"))&&next.is("TEMPORARY")&&t.size()>2&&t.get(2).is("TABLE"))
            return new Reject(1,"TEMPORARY_TABLE_DDL");
        if(verb.is("CREATE")&&(next.is("TRIGGER")||next.is("PROCEDURE")||next.is("FUNCTION")))
            return new Reject(1,"ROUTINE_OR_TRIGGER_DEFINITION");
        if(verb.is("USE")&&t.size()>2&&t.get(2).is("SELECT"))return new Reject(2,"USE_REQUIRES_STATEMENT_BOUNDARY");
        if(!verb.is("SELECT")){
            int target=verb.is("UPDATE")?1:(verb.is("DELETE") && next.is("FROM") ||
                    (verb.is("INSERT") || verb.is("REPLACE")) && next.is("INTO"))?2:-1;
            if(target>0 && target<t.size() && t.get(target).is("TABLE") && (target+1==t.size() || !t.get(target+1).is(".")))
                return new Reject(target,"RESERVED_TABLE_TARGET");
            return null;
        }
        for(int i=1;i<t.size();i++){
            if(t.get(i).is("INTO") && !t.get(i-1).is("."))return new Reject(i,"SELECT_INTO");
            if(t.get(i).is("*")&&i+1<t.size()&&t.get(i+1).is("AS"))return new Reject(i+1,"WILDCARD_ALIAS");
        }
        return tableReferences(t);
    }
}
