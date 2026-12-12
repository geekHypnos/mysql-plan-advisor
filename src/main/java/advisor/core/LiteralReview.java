package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;

/** Numeric conversion findings may emit warnings; only identical plain strings are rewrite proofs. */
final class LiteralReview {
    static void stringPredicate(String sql,Expression e,List<Finding> hits){
        Boolean truth=null;boolean conversion=false;
        if(e instanceof StringValue s){
            var n=asSmallInteger(plainString(sql,s));if(n==null)return;
            truth=n!=0;conversion=true;
        }else if(e instanceof EqualsTo || e instanceof NotEqualsTo){
            var b=(BinaryExpression)e;var l=b.getLeftExpression();var r=b.getRightExpression();
            if(l instanceof StringValue ls && r instanceof StringValue rs){
                if(!identical(sql,ls,rs))return; // no collation inference
                truth=e instanceof EqualsTo;
            }else{
                StringValue s;LongValue i;
                if(l instanceof StringValue str && r instanceof LongValue num){s=str;i=num;}
                else if(r instanceof StringValue str && l instanceof LongValue num){s=str;i=num;}
                else return;
                var n=asSmallInteger(plainString(sql,s));
                var integer=ConstantFilter.integer(i);
                if(n==null || integer.isEmpty() || integer.get().bitLength()>52)return;
                truth=(n.longValue()==integer.get().longValue())==(e instanceof EqualsTo);conversion=true;
            }
        }
        if(truth==null)return;
        hits.add(new Finding(truth?"RES.007":"RES.006",Finding.Severity.INFO,
                (conversion?"按数值转换，此常量条件":"两个相同字符串字面量的比较")+(truth?"为真。":"为假。"),
                List.of(OfflineInput.fragment(sql,e)),conversion?"非数值字符串转换可能产生警告；检查本意，不自动删除条件。":"此判断只针对标出的字面量，不外推到大小写、重音或尾空格不同的字符串。"));
    }
    static boolean identical(String sql,StringValue l,StringValue r){
        String a=plainString(sql,l);return a!=null && a.equals(plainString(sql,r));
    }
    private static String plainString(String sql,StringValue s){
        if(s.getPrefix()!=null && !s.getPrefix().isEmpty())return null;
        String text=(String)OfflineInput.fragment(sql,s).value();
        if(text.length()<2 || !text.startsWith("'") || !text.endsWith("'") || text.indexOf('\\')>=0)return null;
        return text.substring(1,text.length()-1);
    }
    private static Long asSmallInteger(String value){
        if(value==null)return null;
        if(value.matches("[+-]?[0-9]{1,15}"))return Long.valueOf(value);
        if(value.matches("[A-Za-z]+") && !Set.of("nan","inf","infinity").contains(value.toLowerCase(Locale.ROOT)))return 0L;
        return null;
    }
    static void doubleQuotedExpression(String sql,Expression e,List<Finding> hits){
        if(!(e instanceof net.sf.jsqlparser.schema.Column c) || c.getTable()!=null)return;
        String name=c.getColumnName();
        if(name.length()<3 || name.charAt(0)!='"' || name.charAt(name.length()-1)!='"' ||
                name.charAt(1)!=' ' && name.charAt(name.length()-2)!=' ')return;
        hits.add(new Finding("ARG.009",Finding.Severity.INFO,"双引号表达式的边界有空格。",
                List.of(OfflineInput.fragment(sql,c)),"默认模式下这是带空格的字符串；ANSI_QUOTES 下是标识符。先确认会话模式，不自动 trim。"));
    }
    static void precision(String sql,Expression e,List<Finding> hits){
        if(e instanceof ExpressionList<?> list){for(var item:list)precision(sql,item,hits);return;}
        var literal=e instanceof SignedExpression s?s.getExpression():e;
        if(!(literal instanceof DoubleValue))return;
        Evidence evidence;
        if(literal.getASTNode()==null && e instanceof SignedExpression && e.getASTNode()!=null){
            // In 5.2 the unary node can own both tokens with no back-pointer on the magnitude.
            var number=e.getASTNode().jjtGetLastToken();
            var span=new Evidence.Span(number.absoluteBegin-1,number.absoluteEnd-1);
            evidence=Evidence.sql(span,"fragment",sql.substring(span.start(),span.end()),"sql");
        }else evidence=OfflineInput.fragment(sql,literal);
        String text=(String)evidence.value();
        // JSqlParser uses DoubleValue for both: original spelling, not getValue(), distinguishes them.
        boolean approximate=text.indexOf('e')>=0 || text.indexOf('E')>=0;
        hits.add(new Finding("COL.009",Finding.Severity.INFO,approximate?"科学记数法的数值字面量是近似值。":"不带指数的小数字面量是精确值。",
                List.of(evidence),"核对目标列类型、精度和小数位后再判断是否发生转换或舍入；不据此改写数值。"));
    }
}
