package advisor.core;

import java.util.List;
import java.util.ArrayList;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.update.Update;

/** Restrict edits to proven ORDER token ranges on the write and membership predicates in its WHERE tree. */
final class DmlOrderRewrite {
    private record Shape(Table target,List<OrderByElement> order,Expression where){}
    private static Shape shape(Statement stmt){
        return switch(stmt){
            case Update u when u.getLimit()==null && u.getFromItem()==null && SelectGuard.list(u.getJoins()).isEmpty()
                    && SelectGuard.list(u.getStartJoins()).isEmpty() && u.getReturningClause()==null && u.getOutputClause()==null
                    -> new Shape(u.getTable(),SelectGuard.list(u.getOrderByElements()),u.getWhere());
            case Delete d when d.getLimit()==null && SelectGuard.list(d.getTables()).isEmpty() && SelectGuard.list(d.getUsingList()).isEmpty()
                    && SelectGuard.list(d.getJoins()).isEmpty() && d.getReturningClause()==null && d.getOutputClause()==null
                    -> new Shape(d.getTable(),SelectGuard.list(d.getOrderByElements()),d.getWhere());
            default -> throw unsupported();
        };
    }
    static OfflineSqlCandidate remove(String sql,boolean orderIndependent){
        if(!orderIndependent)throw new IllegalArgumentException("必须先核实写入顺序不影响结果、唯一约束和触发器行为。");
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))throw unsupported();
        var stmt=OfflineInput.single(sql);
        var form=shape(stmt);
        var spans=new ArrayList<Evidence.Span>();
        var blocks=membershipFilters(form.where);
        var changed=new java.util.BitSet();
        for(int i=0;i<blocks.size();i++){
            var inner=blocks.get(i);
            if(SelectGuard.list(inner.getOrderByElements()).isEmpty() || inner.getASTNode()==null)continue;
            try{
                spans.add(orderSpan(inner.getOrderByElements(),inner.getASTNode().jjtGetFirstToken(),true));
                changed.set(i);
            }catch(IllegalArgumentException unsupportedInner){/* Preserve this order without suppressing siblings. */}
        }
        if(!form.order.isEmpty())spans.add(orderSpan(form.order,form.target.getASTNode().jjtGetLastToken(),false));
        if(spans.isEmpty())throw unsupported();
        var candidate=new StringBuilder(sql);
        var evidence=new ArrayList<Evidence>();
        for(var span:spans)evidence.add(Evidence.sql(span,"order_by",sql.substring(span.start(),span.end()),"sql"));
        for(var span:spans.reversed())candidate.delete(span.start(),span.end());
        var after=OfflineInput.single(candidate.toString());
        var checked=shape(after);
        var remaining=membershipFilters(checked.where);
        if(after.getClass()!=stmt.getClass() || !checked.order.isEmpty() || blocks.size()!=remaining.size())throw unsupported();
        for(int i=0;i<remaining.size();i++){
            var actual=SelectGuard.list(remaining.get(i).getOrderByElements());
            if(changed.get(i)?!actual.isEmpty():!actual.toString().equals(SelectGuard.list(blocks.get(i).getOrderByElements()).toString()))throw unsupported();
        }
        return new OfflineSqlCandidate("dmlorderby",candidate.toString(),"PENDING_VALIDATION",List.copyOf(evidence),
                List.of("已核实移除写入顺序不会改变约束检查、触发器、表达式副作用或业务并发约定；本工具不执行写入。"));
    }
    // Walk only boolean connectives, never cross a SELECT boundary or inspect scalar subqueries.
    private static List<PlainSelect> membershipFilters(Expression where){
        var result=new ArrayList<PlainSelect>();
        var pending=new java.util.ArrayDeque<Expression>();
        if(where!=null)pending.push(where);
        while(!pending.isEmpty()){
            var e=pending.pop();
            if(e instanceof AndExpression || e instanceof OrExpression){
                var binary=(BinaryExpression)e;
                pending.push(binary.getRightExpression());pending.push(binary.getLeftExpression());
            }else if(e instanceof NotExpression n)pending.push(n.getExpression());
            else if(e instanceof ParenthesedExpressionList<?> par && par.size()==1)pending.push(par.getFirst());
            else{
                var operand=e instanceof ExistsExpression x?x.getRightExpression():
                        e instanceof InExpression in?in.getRightExpression():null;
                if(operand instanceof ParenthesedSelect sub && sub.getSelect() instanceof PlainSelect p &&
                        p.getLimit()==null && p.getFetch()==null && p.getOffset()==null && p.getLimitBy()==null &&
                        p.getForMode()==null && p.getForClause()==null)result.add(p);
            }
        }
        return result;
    }
    private static Evidence.Span orderSpan(List<OrderByElement> order,Token start,boolean inner){
        Token first=null,last=null;
        for(var item:order){
            var expr=item.getExpression();
            var value=expr instanceof IsNullExpression n?n.getLeftExpression():expr;
            if(!(value instanceof Column col) || col.getASTNode()==null)throw unsupported();
            Token begin=col.getASTNode().jjtGetFirstToken();
            if(first==null)first=begin;
            else if(require(last.next,",").next!=begin)throw unsupported();
            last=col.getASTNode().jjtGetLastToken();
            if(expr instanceof IsNullExpression n){
                last=require(last.next,"IS");
                if(n.isNot())last=require(last.next,"NOT");
                last=require(last.next,"NULL");
            }
            if(item.isAscDescPresent())last=require(last.next,item.isAsc()?"ASC":"DESC");
        }
        if(inner ? last.next==null || !")".equals(last.next.image) :
                last.next!=null && last.next.kind!=0 && !";".equals(last.next.image))throw unsupported();
        while(start!=null && !("ORDER".equalsIgnoreCase(start.image) && start.next!=null
                && "BY".equalsIgnoreCase(start.next.image) && start.next.next==first))start=start.next;
        if(start==null)throw unsupported();
        return new Evidence.Span(start.absoluteBegin-1,last.absoluteEnd-1);
    }
    private static Token require(Token t,String image){
        if(t==null || !image.equalsIgnoreCase(t.image))throw unsupported();
        return t;
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持无 LIMIT 的单表 UPDATE/DELETE 顶层或WHERE 中 EXISTS / IN 条件中的无分页列排序（含列 IS [NOT] NULL）。");}
}
