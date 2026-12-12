package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;

import net.sf.jsqlparser.statement.select.*;

/** Only predicate contexts authorize edits. Source/subquery delimiters are never edit targets. */
final class PredicateParentheses {
    static OfflineSqlCandidate remove(String sql){
        var hits=new ArrayList<Evidence>();
        for(var p:SelectGuard.parenthesisBranches(sql))block(sql,p,hits);
        hits.sort(Comparator.comparingInt(e->e.span().start()));
        var candidate=apply(sql,hits);
        SelectGuard.parenthesisBranches(candidate.candidateSql());
        return candidate;
    }
    private static void block(String sql,PlainSelect p,List<Evidence> hits){
        for(var item:p.getSelectItems())nested(sql,item.getExpression(),hits);
        from(sql,p.getFromItem(),hits);
        joins(sql,p.getJoins(),hits);
        predicate(sql,p.getWhere(),hits);
        predicate(sql,p.getHaving(),hits);
        for(var order:SelectGuard.list(p.getOrderByElements()))nested(sql,order.getExpression(),hits);
    }
    private static void from(String sql,FromItem source,List<Evidence> hits){
        if(source instanceof ParenthesedSelect q)sourceBlocks(sql,q.getSelect(),hits);
        else if(source instanceof ParenthesedFromItem group){
            from(sql,group.getFromItem(),hits);joins(sql,group.getJoins(),hits);
        }
    }
    // The full source tree already passed readShape; visit set operands without editing their delimiters.
    private static void sourceBlocks(String sql,Select source,List<Evidence> hits){
        if(source instanceof PlainSelect p)block(sql,p,hits);
        else if(source instanceof ParenthesedSelect q)sourceBlocks(sql,q.getSelect(),hits);
        else if(source instanceof SetOperationList set)set.getSelects().forEach(s->sourceBlocks(sql,s,hits));
        else throw SelectGuard.unsupported();
    }
    private static void joins(String sql,List<Join> joins,List<Evidence> hits){
        for(var j:SelectGuard.list(joins)){
            if(j.getOnExpressions().size()>1)throw SelectGuard.unsupported();
            from(sql,j.getRightItem(),hits);
            for(var on:j.getOnExpressions())predicate(sql,on,hits);
        }
    }
    private static void predicate(String sql,Expression e,List<Evidence> hits){
        visit(sql,e,0,hits);
        nested(sql,e,hits);
    }
    private static void nested(String sql,Expression e,List<Evidence> hits){
        // Find child blocks only. A parenthesized scalar operand/argument is not a predicate.
        if(e instanceof ParenthesedSelect q)sourceBlocks(sql,q.getSelect(),hits);
        else if(e instanceof NotExpression n)nested(sql,n.getExpression(),hits);
        else if(e instanceof ExistsExpression x)nested(sql,x.getRightExpression(),hits);
        else if(e instanceof BinaryExpression b){nested(sql,b.getLeftExpression(),hits);nested(sql,b.getRightExpression(),hits);}
        else if(e instanceof InExpression i)nested(sql,i.getRightExpression(),hits);
        else if(e instanceof ParenthesedExpressionList<?> g)g.forEach(x->nested(sql,x,hits));
        else if(e instanceof Function f && f.getParameters()!=null)f.getParameters().forEach(x->nested(sql,x,hits));
    }
    static OfflineSqlCandidate removeWhere(String sql,Expression where){
        var hits=new ArrayList<Evidence>();
        visit(sql,where,0,hits);
        return apply(sql,hits);
    }
    private static OfflineSqlCandidate apply(String sql,List<Evidence> hits){
        if(hits.isEmpty())throw new IllegalArgumentException("没有可移除的谓词括号。");
        var remove=new BitSet(sql.length());
        for(var hit:hits){remove.set(hit.span().start());remove.set(hit.span().end()-1);}
        var out=new StringBuilder();
        for(int i=0;i<sql.length();){
            if(!remove.get(i)){out.append(sql.charAt(i++));continue;}
            i=remove.nextClearBit(i);
            if(!out.isEmpty() && i<sql.length() && word(out.charAt(out.length()-1)) && word(sql.charAt(i)))out.append(' ');
        }
        String candidate=out.toString();
        return new OfflineSqlCandidate("rmparenthesis",candidate,"PENDING_VALIDATION",hits,
                List.of("只删除布尔谓词边界的冗余括号；不调整操作数顺序或改写函数参数。"));
    }
    private static boolean word(char c){return Character.isLetterOrDigit(c) || c=='_' || c=='?' || c=='\'';}
    private static int precedence(Expression e){
        if(e instanceof OrExpression)return 1;
        if(e instanceof AndExpression)return 2;
        if(e instanceof BinaryExpression || e instanceof InExpression || e instanceof IsNullExpression || e instanceof Between)return 3;
        if(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression child && precedence(child)>0)return 4;
        return -1;
    }
    private static void visit(String sql,Expression e,int parent,List<Evidence> hits){
        if(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression child){
            boolean redundant=precedence(child)>=parent;
            if(redundant){
                var s=ParsedQuery.extent(sql,p);
                if(sql.charAt(s.start())!='(' || sql.charAt(s.end()-1)!=')')throw new IllegalArgumentException("括号原文定位不一致。");
                hits.add(Evidence.sql(s,"predicate_group",sql.substring(s.start(),s.end()),"sql"));
            }
            visit(sql,child,redundant?parent:0,hits);
        }else if(e instanceof AndExpression || e instanceof OrExpression){
            var binary=(BinaryExpression)e;
            visit(sql,binary.getLeftExpression(),precedence(e),hits);
            visit(sql,binary.getRightExpression(),precedence(e),hits);
        }
    }
}
