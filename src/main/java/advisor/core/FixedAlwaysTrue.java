package advisor.core;

import java.nio.charset.StandardCharsets;
import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** Offline compatibility preview only. The fixed Go callback removes true terms even under OR. */
public final class FixedAlwaysTrue {
    private FixedAlwaysTrue(){}
    public static OfflineSqlCandidate preview(String sql){
        if(sql==null||sql.length()>10000||sql.contains("/*!")||sql.contains("/*+"))throw outside();
        var stmt=OfflineInput.single(sql);boolean read=stmt instanceof PlainSelect;
        Expression e;
        if(read){
            var branches=SelectGuard.predicateBranches(sql);var p=branches.getFirst();
            if(branches.size()!=1 || p.getWhere()==null || !SelectGuard.list(p.getJoins()).isEmpty() ||
                    ColumnResolver.resolve(new ParsedQuery(sql,p),Map.of()).blockCount()!=1)throw outside();
            e=p.getWhere();
        }else{
            DmlPreview.create(sql); // require a supported read-side preview; keep SET text unchanged
            e=WriteWhereRewrite.predicate(sql);
        }
        var hits=new ArrayList<Evidence>();
        var span=ParsedQuery.extent(sql,e);
        var remaining=reduce(sql,e,hits);
        if(hits.isEmpty())throw new IllegalArgumentException("没有固定版可以删除或规范化的比较项。");
        int start=remaining==null?ParsedQuery.beforeKeyword(sql,span.start(),"WHERE"):span.start();
        String before=sql.substring(0,start),after=sql.substring(span.end());
        String candidate=before+(remaining==null?" ":(" "+remaining+" "))+after;
        if(read)SelectGuard.predicateBranches(candidate);else DmlPreview.create(candidate);
        return new OfflineSqlCandidate("alwaystrue",candidate.strip(),"SEMANTICS_CHANGE_PREVIEW",hits,
                List.of("固定版按字面量字节比较并删除真项，包括 OR 分支；这可能改变结果或写入范围，仅供对照，不可执行。"));
    }
    private static IllegalArgumentException outside(){return new IllegalArgumentException("不在固定版单查询块谓词预览范围内。");}
    private static String reduce(String sql,Expression e,List<Evidence> hits){
        if(e instanceof ParenthesedExpressionList<?> group && group.size()==1 && group.getFirst() instanceof Expression child){
            var kept=reduce(sql,child,hits);return kept==null?null:"("+kept+")";
        }
        if(e instanceof AndExpression || e instanceof OrExpression){
            var b=(BinaryExpression)e;
            var left=reduce(sql,b.getLeftExpression(),hits);var right=reduce(sql,b.getRightExpression(),hits);
            if(left==null)return right;if(right==null)return left;
            return left+(e instanceof AndExpression?" AND ":" OR ")+right;
        }
        if(!(e instanceof BinaryExpression b) || !(e instanceof EqualsTo || e instanceof NotEqualsTo ||
                e instanceof GreaterThan || e instanceof GreaterThanEquals || e instanceof MinorThan || e instanceof MinorThanEquals))throw outside();
        String left=value(sql,b.getLeftExpression()),right=value(sql,b.getRightExpression());
        var span=ParsedQuery.extent(sql,e);
        String raw=sql.substring(span.start(),span.end()),op=b.getStringExpression();
        if(left!=null && right!=null){
            int cmp=Arrays.compareUnsigned(left.getBytes(StandardCharsets.UTF_8),right.getBytes(StandardCharsets.UTF_8));
            boolean omit=switch(op){case "=" -> cmp==0;case "<>","!=" -> cmp!=0;case "<" -> cmp<0;case ">" -> cmp>0;
                case "<=" -> cmp<=0;case ">=" -> cmp>=0;default ->throw outside();};
            if(omit){hits.add(Evidence.sql(span,"fixed_literal_comparison",raw,"sql"));return null;}
        }
        if(op.equals("<>")){
            var l=ParsedQuery.extent(sql,b.getLeftExpression());var r=ParsedQuery.extent(sql,b.getRightExpression());
            if(!sql.substring(l.end(),r.start()).strip().equals("<>"))throw outside();
            hits.add(Evidence.sql(span,"fixed_comparison_operator",raw,"sql"));
            return sql.substring(l.start(),l.end())+" != "+sql.substring(r.start(),r.end());
        }
        return raw;
    }
    private static String value(String sql,Expression e){
        if(e instanceof Column)return null;
        var span=ParsedQuery.extent(sql,e);var text=sql.substring(span.start(),span.end());
        if(e instanceof LongValue && text.matches("(?:0|[1-9][0-9]*)"))return text;
        if(e instanceof StringValue && text.matches("'[^'\\\\]*'"))return text.substring(1,text.length()-1);
        throw outside(); // no guessed decoding of escapes, hex, parameters or SQL NULL
    }
}
