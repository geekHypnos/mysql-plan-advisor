package advisor.core;

import java.util.List;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.update.Update;

/** Remove only the outer ordering, never an order in a subquery. */
final class DmlOrderRewrite {
    private record Shape(Table target,List<OrderByElement> order){}
    private static Shape shape(Statement stmt){
        return switch(stmt){
            case Update u when u.getLimit()==null && u.getFromItem()==null && SelectGuard.list(u.getJoins()).isEmpty()
                    && SelectGuard.list(u.getStartJoins()).isEmpty() && u.getReturningClause()==null && u.getOutputClause()==null
                    -> new Shape(u.getTable(),SelectGuard.list(u.getOrderByElements()));
            case Delete d when d.getLimit()==null && SelectGuard.list(d.getTables()).isEmpty() && SelectGuard.list(d.getUsingList()).isEmpty()
                    && SelectGuard.list(d.getJoins()).isEmpty() && d.getReturningClause()==null && d.getOutputClause()==null
                    -> new Shape(d.getTable(),SelectGuard.list(d.getOrderByElements()));
            default -> throw unsupported();
        };
    }
    static OfflineSqlCandidate remove(String sql,boolean orderIndependent){
        if(!orderIndependent)throw new IllegalArgumentException("必须先核实写入顺序不影响结果、唯一约束和触发器行为。");
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))throw unsupported();
        var stmt=OfflineInput.single(sql);
        var form=shape(stmt);
        if(form.order.isEmpty())throw unsupported();
        Token first=null,last=null;
        for(var item:form.order){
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
        if(last.next!=null && last.next.kind!=0 && !";".equals(last.next.image))throw unsupported();
        Token start=form.target.getASTNode().jjtGetLastToken();
        while(start!=null && !("ORDER".equalsIgnoreCase(start.image) && start.next!=null
                && "BY".equalsIgnoreCase(start.next.image) && start.next.next==first))start=start.next;
        if(start==null)throw unsupported();
        var span=new Evidence.Span(start.absoluteBegin-1,last.absoluteEnd-1);
        String candidate=sql.substring(0,span.start())+sql.substring(span.end());
        var after=OfflineInput.single(candidate);
        if(after.getClass()!=stmt.getClass() || !shape(after).order.isEmpty())throw unsupported();
        return new OfflineSqlCandidate("dmlorderby",candidate,"PENDING_VALIDATION",
                List.of(Evidence.sql(span,"order_by",sql.substring(span.start(),span.end()),"sql")),
                List.of("已核实移除写入顺序不会改变约束检查、触发器、表达式副作用或业务并发约定；本工具不执行写入。"));
    }
    private static Token require(Token t,String image){
        if(t==null || !image.equalsIgnoreCase(t.image))throw unsupported();
        return t;
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持无 LIMIT 的单表 UPDATE/DELETE 顶层列或列 IS [NOT] NULL 排序。");}
}
