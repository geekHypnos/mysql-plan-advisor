package advisor.core;

import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;

/** Static review only. MySQL comparison equality associates left; assignment is not comparison. */
final class ChainedComparison {
    private static final Pattern ID=Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]*|`(?:[^`\\r\\n]|``)+`");
    private static final Pattern NUMBER=Pattern.compile("[0-9]+");
    private static final Set<String> BOUNDARY=Set.of("AND","OR",")",";","GROUP","HAVING","ORDER","LIMIT");
    private record Chain(int start,int middleEnd,int end){}

    static List<Finding> review(String sql,Function<String,List<Finding>> entry){return review(sql,entry,false);}
    static List<Finding> review(String sql,Function<String,List<Finding>> entry,boolean fixedPolicy){
        try{return entry.apply(sql);}
        catch(IllegalArgumentException original){
            if(!(original.getCause() instanceof JSQLParserException) || sql.contains("/*!") || sql.contains("/*+"))throw original;
            var chains=chains(sql);
            if(chains.isEmpty())throw original;
            var inserted=new int[2*chains.size()];
            var text=new StringBuilder(sql.length()+inserted.length);
            int pos=0,i=0;
            for(var chain:chains){
                text.append(sql,pos,chain.start);inserted[i++]=text.length();text.append('(');
                text.append(sql,chain.start,chain.middleEnd);inserted[i++]=text.length();text.append(')');
                pos=chain.middleEnd;
            }
            String grouped=text.append(sql,pos,sql.length()).toString();
            // Re-run the normal single-statement review. Only publish if its actual WHERE
            // AST confirms every synthetic grouping; strings, assignments etc. cannot qualify.
            var findings=new ArrayList<Finding>();
            var confirmed=new HashSet<Evidence.Span>();
            for(var hit:entry.apply(grouped)){
                var evidence=new ArrayList<Evidence>();
                for(var e:hit.evidence()){
                    if(e.span()==null){evidence.add(e);continue;}
                    int start=sourceOffset(e.span().start(),inserted),end=sourceOffset(e.span().end(),inserted);
                    var span=new Evidence.Span(start,end);
                    if(hit.code().equals("RES.009"))confirmed.add(span);
                    Object value=e.value();
                    if(value.equals(grouped.substring(e.span().start(),e.span().end())))value=sql.substring(start,end);
                    evidence.add(Evidence.sql(span,fixedPolicy&&hit.code().equals("RES.009")?"ungrouped_equality_chain":e.metric(),value,e.unit()));
                }
                findings.add(new Finding(hit.code(),hit.severity(),hit.message(),evidence,hit.recommendation()));
            }
            if(chains.stream().anyMatch(c->!confirmed.contains(new Evidence.Span(c.start,c.end))))throw original;
            return List.copyOf(findings);
        }
    }
    private static int sourceOffset(int offset,int[] inserted){
        int idx=Arrays.binarySearch(inserted,offset);
        return offset-(idx>=0?idx:-idx-1);
    }
    private static List<Chain> chains(String sql){
        var parser=CCJSqlParserUtil.newParser(sql);
        var tokens=new ArrayList<Token>();
        for(var t=parser.getNextToken();t.kind!=0;t=parser.getNextToken())tokens.add(t);
        var result=new ArrayList<Chain>();
        if(tokens.isEmpty() || !Set.of("SELECT","UPDATE","DELETE").contains(image(tokens,0)))return result;
        for(int i=0;i<tokens.size();i++){
            if(!Set.of("WHERE","AND","OR").contains(image(tokens,i)))continue;
            int a=i+1,b=operandEnd(tokens,a);
            if(b==a || !image(tokens,b).equals("="))continue;
            int c=operandEnd(tokens,b+1);
            if(c==b+1 || !image(tokens,c).equals("="))continue;
            int d=operandEnd(tokens,c+1);
            if(d==c+1 || d<tokens.size() && !BOUNDARY.contains(image(tokens,d)))continue;
            result.add(new Chain(tokens.get(a).absoluteBegin-1,tokens.get(c-1).absoluteEnd-1,tokens.get(d-1).absoluteEnd-1));
            i=d-1;
        }
        return result;
    }
    private static String image(List<Token> tokens,int i){return i<tokens.size()?tokens.get(i).image.toUpperCase(Locale.ROOT):"";}
    private static int operandEnd(List<Token> tokens,int start){
        if(start>=tokens.size())return start;
        String t=tokens.get(start).image;
        if(NUMBER.matcher(t).matches() || t.startsWith("'") && t.endsWith("'") || t.equals("?"))return start+1;
        if(!ID.matcher(t).matches())return start;
        int i=start+1;
        while(i+1<tokens.size() && image(tokens,i).equals(".") && ID.matcher(tokens.get(i+1).image).matches())i+=2;
        return i;
    }
    static void inspectWhere(String sql,Expression e,List<Finding> hits){
        while(e instanceof ParenthesedExpressionList<?> p && p.size()==1)e=p.getFirst();
        if(e instanceof OrExpression || e instanceof AndExpression){
            var b=(BinaryExpression)e;inspectWhere(sql,b.getLeftExpression(),hits);inspectWhere(sql,b.getRightExpression(),hits);
        }else if(e instanceof EqualsTo eq){
            var left=eq.getLeftExpression();
            while(left instanceof ParenthesedExpressionList<?> p && p.size()==1)left=p.getFirst();
            if(left instanceof EqualsTo)hits.add(new Finding("RES.009",Finding.Severity.INFO,"等值比较的结果又参与等值比较。",
                    List.of(OfflineInput.fragment(sql,e)),"若本意是三个值相等，应分别比较并明确 NULL 语义；不自动改写。"));
        }
    }
}
