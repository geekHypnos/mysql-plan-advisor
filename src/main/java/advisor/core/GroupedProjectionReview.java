package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.*;

/** Syntactic screening only: no offline assertion about functional dependencies or server acceptance. */
final class GroupedProjectionReview {
    private static final Set<String> SCALARS=Set.of("ABS","COALESCE","CONCAT","DATE","DAY","IF","IFNULL","LENGTH",
            "LOWER","MONTH","NULLIF","ROUND","TRIM","UPPER","YEAR");
    private final List<Column> possibleKeys=new ArrayList<>();
    private final List<Expression> groupedExpressions=new ArrayList<>();

    static Optional<Expression> firstUncovered(PlainSelect block){
        var group=block.getGroupBy();
        if(group==null || group.getGroupByExpressionList()==null || group.getGroupByExpressionList().isEmpty())
            return Optional.empty();
        var check=new GroupedProjectionReview();
        var items=block.getSelectItems();
        for(Object k:group.getGroupByExpressionList()){
            if(!(k instanceof Expression term))return Optional.empty();
            term=unwrap(term);
            if(term instanceof LongValue ordinal){
                var n=ordinal.getBigIntegerValue();
                if(n.signum()<=0 || n.bitLength()>31 || n.intValue()>items.size() ||
                        items.stream().anyMatch(i->i.getExpression() instanceof AllColumns))return Optional.empty();
                check.key(items.get(n.intValue()-1).getExpression());
            }else{
                check.key(term);
                if(term instanceof Column col && col.getTable()==null)
                    for(var item:items)if(item.getAlias()!=null && id(col.getColumnName()).equalsIgnoreCase(id(item.getAlias().getName())))
                        // A source column can shadow this alias. Without schema do not flag either interpretation.
                        check.key(item.getExpression());
            }
        }
        check.fixed(block.getWhere());
        for(var item:items){
            Expression missing=check.uncovered(item.getExpression());
            if(missing!=null)return Optional.of(missing);
        }
        return Optional.empty();
    }

    private static Expression unwrap(Expression e){
        while(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression child)e=child;
        return e;
    }
    private void key(Expression e){
        e=unwrap(e);
        if(e instanceof Column c)possibleKeys.add(c);
        else groupedExpressions.add(e);
    }
    private void fixed(Expression e){
        e=unwrap(e);
        if(e instanceof AndExpression a){fixed(a.getLeftExpression());fixed(a.getRightExpression());}
        else if(e instanceof EqualsTo eq){
            var l=unwrap(eq.getLeftExpression());var r=unwrap(eq.getRightExpression());
            if(l instanceof Column c && literal(r))possibleKeys.add(c);
            else if(r instanceof Column c && literal(l))possibleKeys.add(c);
        }else if(e instanceof IsNullExpression n && !n.isNot() && n.getLeftExpression() instanceof Column c)
            possibleKeys.add(c);
    }
    private static boolean literal(Expression e){
        return e instanceof StringValue || e instanceof LongValue || e instanceof DoubleValue || e instanceof JdbcParameter;
    }
    private static String id(String s){
        return s.startsWith("`") && s.endsWith("`") && s.length()>1?s.substring(1,s.length()-1).replace("``","`"):s;
    }
    private static boolean mayBeSame(Column a,Column b){
        if(!id(a.getColumnName()).equalsIgnoreCase(id(b.getColumnName())))return false;
        var l=a.getTable();var r=b.getTable();
        if(l==null || r==null)return true;
        if(!id(l.getName()).equalsIgnoreCase(id(r.getName())))return false;
        return l.getSchemaName()==null || r.getSchemaName()==null || id(l.getSchemaName()).equalsIgnoreCase(id(r.getSchemaName()));
    }
    private static boolean sameTerm(Expression a,Expression b){
        a=unwrap(a);b=unwrap(b);
        if(a.getClass()!=b.getClass())return false;
        if(a instanceof Column c)return mayBeSame(c,(Column)b);
        if(a.toString().equals(b.toString()))return true;
        if(a instanceof BinaryExpression l && b instanceof BinaryExpression r)
            return l.getStringExpression().equals(r.getStringExpression()) && sameTerm(l.getLeftExpression(),r.getLeftExpression())
                    && sameTerm(l.getRightExpression(),r.getRightExpression());
        if(a instanceof Function f && b instanceof Function g && SCALARS.contains(f.getName().toUpperCase(Locale.ROOT))
                && f.getName().equalsIgnoreCase(g.getName()) && f.getParameters()!=null && g.getParameters()!=null
                && f.getParameters().size()==g.getParameters().size()){
            for(int i=0;i<f.getParameters().size();i++)if(!sameTerm(f.getParameters().get(i),g.getParameters().get(i)))return false;
            return true;
        }
        return false;
    }
    private Expression uncovered(Expression e){
        e=unwrap(e);
        if(e instanceof Column c)return possibleKeys.stream().anyMatch(k->mayBeSame(c,k))?null:c;
        if(e instanceof AllColumns)return e;
        for(var key:groupedExpressions)if(sameTerm(key,e))return null;
        if(e instanceof BinaryExpression b){
            var left=uncovered(b.getLeftExpression());
            return left!=null?left:uncovered(b.getRightExpression());
        }
        if(e instanceof Function f && SCALARS.contains(f.getName().toUpperCase(Locale.ROOT)))
            for(var arg:SelectGuard.list(f.getParameters())){
                var missing=uncovered(arg);
                if(missing!=null)return missing;
            }
        // Do not descend into aggregate arguments, unknown routines, windows or subqueries.
        // Nested query blocks get a fresh group analysis via the normal tree walk.
        return null;
    }
}
