package advisor.core;

import java.util.*;
import advisor.core.MembershipJoin.Scope;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.select.*;
import static advisor.core.AutomaticShape.*;
import static advisor.core.SelectGuard.*;

/** Entire positive WHERE membership only. The derived relation has one row per eligible key. */
final class SemiKeys {
    private final Scope outer,inner;
    private final Column left,right;
    private final List<String> projection=new ArrayList<>();
    private record Condition(Column column,List<Expression> values){}
    private final List<Condition> conditions=new ArrayList<>();
    private final String filter;
    private final Evidence.Span span;

    SemiKeys(ParsedQuery query){
        var p=query.ast();
        outer=scope(p);
        require(p.getSelectItems().size()<=8);
        for(var item:p.getSelectItems()){
            var alias=item.getAlias();
            require(alias==null || !alias.getName().equalsIgnoreCase("mpa_keys"));
            projection.add(outer.reference(column(item.getExpression()))+(alias==null?"":alias.toString()));
        }
        require(p.getWhere() instanceof InExpression in && !in.isNot() && in.getRightExpression() instanceof ParenthesedSelect);
        var in=(InExpression)p.getWhere();
        var sub=(ParenthesedSelect)in.getRightExpression();
        require(sub.getSelect() instanceof PlainSelect);
        var q=(PlainSelect)sub.getSelect();
        inner=scope(q);
        require(!outer.owner().equalsIgnoreCase(inner.owner()) && !outer.table().getName().equalsIgnoreCase(inner.table().getName()));
        require(q.getSelectItems().size()==1 && q.getSelectItem(0).getAlias()==null);
        left=column(in.getLeftExpression());
        right=column(q.getSelectItem(0).getExpression());
        outer.reference(left);
        inner.reference(right);
        var where=q.getWhere();
        if(where instanceof ParenthesedExpressionList<?> wrapped && wrapped.size()==1)where=wrapped.getFirst();
        if(where instanceof OrExpression or){
            equality(or.getLeftExpression());
            equality(or.getRightExpression());
        }else if(where instanceof InExpression list){
            require(!list.isNot() && list.getRightExpression() instanceof ParenthesedExpressionList<?>);
            var values=(ParenthesedExpressionList<?>)list.getRightExpression();
            require(values.size()>=2 && values.size()<=16);
            keyFilter(list.getLeftExpression(),new ArrayList<>(values));
        }else if(where!=null){
            var terms=new ArrayList<Expression>();
            MembershipJoin.conjuncts(where,terms);
            require(terms.size()<=2);
            for(var term:terms){
                require(term instanceof EqualsTo || term instanceof GreaterThan || term instanceof GreaterThanEquals);
                var test=(BinaryExpression)term;
                require(ConstantFilter.integer(test.getRightExpression()).isPresent());
                conditions.add(new Condition(column(test.getLeftExpression()),List.of(test.getRightExpression())));
            }
        }
        filter=where==null?null:MembershipJoin.filter(where,inner);
        span=new Evidence.Span(ParsedQuery.span(left).start(),ParsedQuery.span(sub).end());
    }
    private void equality(Expression e){
        require(e instanceof EqualsTo);
        var eq=(EqualsTo)e;
        keyFilter(eq.getLeftExpression(),List.of(eq.getRightExpression()));
    }
    private void keyFilter(Expression ref,List<Expression> values){
        var col=column(ref);
        require(inner.reference(col).equalsIgnoreCase(inner.reference(right)));
        require(values.stream().allMatch(v->ConstantFilter.integer(v).isPresent()));
        conditions.add(new Condition(col,values));
    }
    private static void require(boolean ok){if(!ok)throw new Invalid(Issue.SHAPE_UNSUPPORTED);}
    private static Column column(Expression e){
        if(e instanceof Column c)return c;
        throw new Invalid(Issue.COLUMN_NOT_BOUND);
    }
    private static boolean unrestricted(PlainSelect p){
        return p.getDistinct()==null && p.getOrderByElements()==null && p.getHaving()==null &&
                p.getLimit()==null && p.getOffset()==null;
    }
    private static Scope scope(PlainSelect p){
        require(unrestricted(p) && p.getGroupBy()==null && list(p.getJoins()).isEmpty() &&
                p.getFromItem() instanceof Table t && t.getSchemaName()==null);
        var scope=new Scope((Table)p.getFromItem());
        require(!scope.owner().equalsIgnoreCase("mpa_keys") && !scope.table().getName().equalsIgnoreCase("mpa_keys"));
        return scope;
    }
    Map<String,Set<String>> refs(){
        var refs=new LinkedHashMap<String,Set<String>>();
        refs.put(outer.table().getName(),outer.required());
        refs.put(inner.table().getName(),inner.required());
        return refs;
    }
    Issue prove(Map<String,CreateTable> tables){
        var a=tables.get(outer.table().getName());
        var b=tables.get(inner.table().getName());
        var type=TableUniqueness.integerDomain(a,left.getColumnName());
        if(type==null || !type.equals(TableUniqueness.integerDomain(b,right.getColumnName())))return Issue.KEY_DOMAIN_MISMATCH;
        for(var condition:conditions)for(var value:condition.values())
            if(!TableUniqueness.fits(b,condition.column().getColumnName(),value))
                return Issue.FILTER_DOMAIN_UNPROVEN;
        return null;
    }
    OptimizationCandidates build(SqlRules.Matches matches,MetadataReader md){
        String keys=MembershipJoin.groupedKeys(inner.table(),"mpa_keys",inner.reference(right),"",filter);
        String sql="SELECT "+String.join(", ",projection)+" FROM "+outer.table()+" INNER JOIN "+keys+
                " ON "+outer.reference(left)+" = mpa_keys."+right.getColumnName();
        verify(sql);
        var edit=new OptimizationCandidates.Edit("POSITIVE_IN_SEMIJOIN",0,span);
        return new OptimizationCandidates(List.of(new OptimizationCandidates.Choice("C1",sql,List.of(edit),
                List.of("仅正向 WHERE IN；先过滤内表，再按同域整数键去重回连，保留外层重复行；NULL 不命中。"))),List.of());
    }
    void verify(String sql){
        var p=parseForAnalysis(sql).ast();
        require(unrestricted(p) && p.getWhere()==null && p.getGroupBy()==null && list(p.getJoins()).size()==1 &&
                outer.table().toString().equals(String.valueOf(p.getFromItem())) &&
                projection.equals(p.getSelectItems().stream().map(Object::toString).toList()));
        var j=p.getJoins().getFirst();
        require(j.isInner() && j.getOnExpressions().size()==1 && list(j.getUsingColumns()).isEmpty() &&
                j.getRightItem() instanceof ParenthesedSelect sub && sub.getAlias()!=null &&
                "mpa_keys".equals(sub.getAlias().getName()) && sub.getSelect() instanceof PlainSelect);
        var on=j.getOnExpressions().iterator().next();
        require(on instanceof EqualsTo eq && (outer.owner()+"."+left.getColumnName()).equals(eq.getLeftExpression().toString())
                && ("mpa_keys."+right.getColumnName()).equals(eq.getRightExpression().toString()));
        var q=(PlainSelect)((ParenthesedSelect)j.getRightItem()).getSelect();
        String key=inner.owner()+"."+right.getColumnName();
        require(unrestricted(q) && list(q.getJoins()).isEmpty() && inner.table().toString().equals(String.valueOf(q.getFromItem()))
                && q.getSelectItems().size()==1 && key.equals(q.getSelectItem(0).toString()) &&
                q.getGroupBy()!=null && q.getGroupBy().getGroupByExpressionList().size()==1 &&
                key.equals(q.getGroupBy().getGroupByExpressionList().getFirst().toString()));
        // The source filter is rendered from the checked, qualified AST, never copied from SQL.
        // Require exact qualified operands and operator/list order in the reparsed derived table.
        if(filter==null)require(q.getWhere()==null);
        else {
            require(q.getWhere()!=null && q.getWhere().toString().equals(filter));
            require(MembershipJoin.filter(q.getWhere(),new Scope(inner.table())).equals(filter));
        }
    }
}
