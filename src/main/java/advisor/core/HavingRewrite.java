package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.select.*;

/** Move row predicates only; HAVING over an aggregate is not a row predicate. */
final class HavingRewrite {
    static OfflineSqlCandidate push(String sql){return push(null,sql);}
    static OfflineSqlCandidate push(java.sql.Connection borrowed,String sql){
        if(borrowed!=null && sql!=null && SelectGuard.tokens(sql).contains("?"))throw new UnboundParameterException();
        if(!(OfflineInput.single(sql) instanceof PlainSelect p) || p.getHaving()==null || p.getLimit()!=null ||
                !(p.getFromItem() instanceof Table table) || !SelectGuard.list(p.getJoins()).isEmpty())throw unsupported();
        if(p.getGroupBy()!=null)return GroupedHaving.push(borrowed,sql,p,table);
        String owner=table.getAlias()==null?table.getName():table.getAlias().getName();
        Set<String> projected=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for(var item:p.getSelectItems()){
            if(item.getAlias()!=null || !(item.getExpression() instanceof Column col) || !owned(col,owner)
                    || !projected.add(col.getColumnName()))throw unsupported();
        }
        if(!rowFilter(p.getHaving(),owner,projected))throw unsupported();
        var expr=ParsedQuery.extent(sql,p.getHaving());
        var start=table.getASTNode().jjtGetLastToken();
        while(start!=null && !("HAVING".equalsIgnoreCase(start.image) && start.next!=null && start.next.absoluteBegin-1==expr.start()))start=start.next;
        if(start==null)throw unsupported();
        int pos=start.absoluteBegin-1;
        var span=new Evidence.Span(pos,expr.end());
        String candidate;
        if(p.getWhere()==null)candidate=sql.substring(0,pos)+"WHERE"+sql.substring(start.absoluteEnd-1);
        else{
            var where=ParsedQuery.extent(sql,p.getWhere());
            if(!sql.substring(where.end(),pos).isBlank() || !sql.substring(start.absoluteEnd-1,expr.start()).isBlank())throw unsupported();
            candidate=sql.substring(0,where.start())+"("+sql.substring(where.start(),where.end())+") AND ("+sql.substring(expr.start(),expr.end())+")"+sql.substring(span.end());
        }
        var checked=SelectGuard.parseForPredicateRewrite(candidate,borrowed!=null);
        if(ColumnResolver.resolve(checked,Map.of()).blockCount()!=1)throw unsupported();
        return new OfflineSqlCandidate("having",candidate,"PENDING_VALIDATION",
                List.of(Evidence.sql(span,"having",sql.substring(span.start(),span.end()),"sql")),
                List.of("无分组或聚合，过滤仅引用同一基础表直接投影的列。"));
    }
    private static boolean owned(Column c,String owner){return c.getTable()==null || owner.equals(c.getTable().getFullyQualifiedName());}
    private static boolean rowFilter(Expression e,String owner,Set<String> projected){
        if(e instanceof ParenthesedExpressionList<?> par && par.size()==1 && par.getFirst() instanceof Expression child)
            return rowFilter(child,owner,projected);
        if(e instanceof IsNullExpression n)return projected(n.getLeftExpression(),owner,projected);
        if(e instanceof Between b)return projected(b.getLeftExpression(),owner,projected) &&
                literal(b.getBetweenExpressionStart()) && literal(b.getBetweenExpressionEnd());
        if(e instanceof InExpression in)return projected(in.getLeftExpression(),owner,projected) &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> values && SelectGuard.movableMembership(values);
        if(!(e instanceof BinaryExpression binary))return false;
        var left=binary.getLeftExpression();var right=binary.getRightExpression();
        if(e instanceof AndExpression || e instanceof OrExpression)return rowFilter(left,owner,projected)&&rowFilter(right,owner,projected);
        if(!(e instanceof EqualsTo || e instanceof NotEqualsTo || e instanceof GreaterThan || e instanceof GreaterThanEquals ||
                e instanceof MinorThan || e instanceof MinorThanEquals))return false;
        boolean l=projected(left,owner,projected),r=projected(right,owner,projected);
        return l && (r || literal(right)) || r && literal(left);
    }
    private static boolean projected(Expression e,String owner,Set<String> names){
        return e instanceof Column c && owned(c,owner) && names.contains(c.getColumnName());
    }
    private static boolean literal(Object e){return e instanceof LongValue || e instanceof StringValue || e instanceof JdbcParameter;}
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("只前移单表非聚合查询中可绑定到直接投影列的行过滤条件。");}
}
