package advisor.core;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import static net.sf.jsqlparser.parser.CCJSqlParserConstants.*;

/** Lex the caller's original text after single-statement validation; never inspect compatibility placeholders. */
final class SourceTokenReview {
    private static final Pattern DOTTED_PREFIX=Pattern.compile("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}");
    static boolean idName(String raw){
        String name=(raw.startsWith("`") && raw.endsWith("`") && raw.length()>1
                ?raw.substring(1,raw.length()-1):raw).toLowerCase(Locale.ROOT);
        return name.equals("id") || name.endsWith("_id");
    }
    static void inspect(String sql,List<Finding> hits){
        var parser=CCJSqlParserUtil.newParser(sql);
        Token first=parser.getToken(1);
        boolean date=false,ip=false,pipes=false,unicode=false,nameStyle=false,dotSpace=false,nullUsage=false;
        boolean inDefinition=first!=null && (first.image.equalsIgnoreCase("CREATE") || first.image.equalsIgnoreCase("ALTER"));
        Token previous=null,beforePrevious=null;
        for(Token t=parser.getNextToken();t.kind!=0;beforePrevious=previous,previous=t,t=parser.getNextToken()){
            int start=t.absoluteBegin-1;
            String word=t.image;
            if(!unicode || !nameStyle){
                int flags=identifier(sql,hits,t,unicode,nameStyle);
                unicode|=(flags&1)!=0;nameStyle|=(flags&2)!=0;
            }
            if(!nullUsage && t.kind==K_NULL){
                nullUsage=true;
                add(hits,sql,"COL.011",start,t.absoluteEnd-1,"语句显式使用 NULL。","分别核对缺失值、空值比较和可空约束的语义；不建议一律替换为零或空字符串。");
            }
            if(!dotSpace && word.equals(".") && qualifierPart(previous)){
                var next=parser.getToken(1);
                int a=t.absoluteEnd-1,b=next.absoluteBegin-1;
                if((qualifierPart(next) || next.image.equals("*")) && b>a && sql.substring(a,b).isBlank()){
                    dotSpace=true;
                    add(hits,sql,"STA.002",previous.absoluteBegin-1,next.absoluteEnd-1,"限定名称的点号后有空白。","按命名格式约定去掉空白；不影响访问路径。");
                }
            }
            if(word.equalsIgnoreCase("SELECT"))inDefinition=false;
            if(!ip && !(inDefinition && commentValue(previous,beforePrevious)) && word.length()>1 && (word.charAt(0)=='\'' || word.charAt(0)=='"')){
                var match=DOTTED_PREFIX.matcher(word).region(1,word.length()-1);
                if(match.lookingAt()){
                    ip=true;
                    add(hits,sql,"LIT.001",start+1,start+match.end(),"引号内文本以 IPv4 形式的数字串开头。",
                            "确认地址是否有效以及实际列类型；字面量也可能是转换函数的参数，不能推断存储方式。");
                }
            }else if(!pipes && word.equals("||")){
                pipes=true;
                add(hits,sql,"FUN.003",start,t.absoluteEnd-1,"双竖线运算符的含义取决于会话 SQL 模式。",
                        "确认业务需要逻辑 OR 还是字符串连接，并检查 PIPES_AS_CONCAT 和 NULL 语义。");
            }else if(!date && (previous==null || !previous.image.equals("-")) &&
                    (word.length()==2 || word.length()==4) && digits(word,4)){
                if(!parser.getToken(1).image.equals("-") || !digits(parser.getToken(2).image,2))continue;
                if(parser.getToken(3).image.equals("-") && digits(parser.getToken(4).image,2)){
                    date=true;
                    add(hits,sql,"LIT.002",start,parser.getToken(4).absoluteEnd-1,"形似日期的数字序列未加引号，会按减法计算。",
                            "若本意是日期，使用日期参数或明确的日期字面量；若本意是减法则保留。");
                }
            }
        }
    }
    /** Safe without a semantic parser: identifiers and their source spans only, never executable SQL. */
    static List<Finding> identifierStyle(String sql){
        var p=CCJSqlParserUtil.newParser(sql);var hits=new java.util.ArrayList<Finding>();int seen=0;
        for(var t=p.getNextToken();t.kind!=0 && seen!=3;t=p.getNextToken())
            seen|=identifier(sql,hits,t,(seen&1)!=0,(seen&2)!=0);
        return List.copyOf(hits);
    }
    private static int identifier(String sql,List<Finding> hits,Token t,boolean unicode,boolean style){
        String word=t.image;boolean quoted=t.kind==S_QUOTED_IDENTIFIER && word.startsWith("`");
        if(!(quoted || t.kind==S_IDENTIFIER))return 0;
        int a=t.absoluteBegin-1,b=t.absoluteEnd-1,flags=0;
        if(a<0 || b>sql.length() || !sql.regionMatches(a,word,0,word.length()) || b-a!=word.length())return 0;
        if(!unicode && word.chars().anyMatch(c->c>127)){
            flags|=1;add(hits,sql,"KWR.004",a,b,"标识符包含非 ASCII 字符。","核对团队命名与跨工具兼容性；不是性能问题，不自动改名。");
        }
        if(!style && (word.contains("__") || quoted && nonstandardQuoted(word))){
            flags|=2;add(hits,sql,"STA.004",a,b,"标识符不符合该命名约定。","检查特殊字符、连续下划线或反引号内的大小写混用；避免更改已有调用契约。");
        }
        return flags;
    }
    private static boolean qualifierPart(Token t){
        if(t==null || t.kind==0 || t.image.isEmpty())return false;
        int c=t.image.codePointAt(0);
        return Character.isLetter(c) || c=='_' || t.kind==S_QUOTED_IDENTIFIER && t.image.startsWith("`");
    }
    private static boolean nonstandardQuoted(String word){
        boolean lower=false,upper=false;
        for(int i=1;i<word.length()-1;i++){
            char c=word.charAt(i);
            if(c>='a' && c<='z')lower=true;
            else if(c>='A' && c<='Z')upper=true;
            else if((c<'0' || c>'9') && c!='_' && c!='`')return true;
        }
        return word.length()==2 || lower && upper;
    }
    private static boolean commentValue(Token previous,Token before){
        return previous!=null && (previous.image.equalsIgnoreCase("COMMENT") ||
                previous.image.equals("=") && before!=null && before.image.equalsIgnoreCase("COMMENT"));
    }
    private static boolean digits(String s,int max){
        if(s.isEmpty() || s.length()>max)return false;
        for(int i=0;i<s.length();i++)if(s.charAt(i)<'0' || s.charAt(i)>'9')return false;
        return true;
    }
    private static void add(List<Finding> hits,String sql,String code,int start,int end,String message,String advice){
        var e=Evidence.sql(new Evidence.Span(start,end),"fragment",sql.substring(start,end),"sql");
        hits.add(new Finding(code,Finding.Severity.INFO,message,List.of(e),advice));
    }
}
