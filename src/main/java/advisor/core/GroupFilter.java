package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import static advisor.core.AutomaticShape.*;

/** Exact key membership is constant over a group, including the rejected NULL group. */
final class GroupFilter {
    static final String RULE="GROUP_KEY_IN_PUSH";
    private final String table,key,sql;
    private final Evidence.Span span;
    private final Set<String> refs=new HashSet<>();
    private final List<EqualsTo> filters=new ArrayList<>();
    private static void require(boolean ok){if(!ok)throw new Invalid(Issue.GROUP_IN_UNPROVEN);}
    private String column(Object e){
        require(e instanceof Column c && c.getTable()==null);
        String name=SelectGuard.id(((Column)e).getColumnName());
        refs.add(name);
        return name;
    }
    GroupFilter(ParsedQuery query){
        var p=query.ast();
        var t=(Table)p.getFromItem();
        require(t.getSchemaName()==null && t.getAlias()==null && SelectGuard.list(p.getJoins()).isEmpty()
                && p.getLimit()==null && p.getOffset()==null && p.getGroupBy()!=null && p.getSelectItems().size()==2
                && p.getSelectItems().stream().allMatch(i->i.getAlias()==null)
                && SelectGuard.tokens(p.getSelectItem(1).getExpression().toString()).equals(List.of("COUNT","(","*",")")));
        table=SelectGuard.id(t.getName());
        key=column(p.getSelectItem(0).getExpression());
        var keys=p.getGroupBy().getGroupByExpressionList();
        require(keys!=null && keys.size()==1 && key.equals(column(keys.getFirst())));
        var order=p.getOrderByElements();
        if(order!=null)require(order.size()==1 && order.getFirst().isAsc() && key.equals(column(order.getFirst().getExpression())));
        require(p.getHaving() instanceof InExpression in && !in.isNot() && key.equals(column(in.getLeftExpression()))
                && in.getRightExpression() instanceof ParenthesedExpressionList<?> values && !values.isEmpty()
                && values.stream().allMatch(v->v instanceof StringValue s && s.getValue().matches("[a-zA-Z0-9 _-]{1,64}")));
        if(p.getWhere() instanceof OrExpression or){
            filter(or.getLeftExpression());filter(or.getRightExpression());
        }else if(p.getWhere()!=null)filter(p.getWhere());
        span=query.extent(p.getHaving());
        var b=GroupedHaving.boundaries(query.sql(),p);
        sql=GroupedHaving.splice(query.sql(),p,b.group(),b.having(),b.end(),
                List.of(query.sql().substring(span.start(),span.end())),List.of());
        SelectGuard.parseForGroupedHaving(sql);
    }
    private void filter(Expression e){
        require(e instanceof EqualsTo eq && eq.getRightExpression() instanceof LongValue
                && !key.equalsIgnoreCase(column(eq.getLeftExpression())));
        filters.add((EqualsTo)e);
    }
    Map<String,Set<String>> refs(){return Map.of(table,refs);}
    String key(){return key;}
    String sql(){return sql;}
    Issue prove(CreateTable ddl){
        for(var eq:filters)if(!TableUniqueness.fits(ddl,column(eq.getLeftExpression()),eq.getRightExpression()))
            return Issue.FILTER_DOMAIN_UNPROVEN;
        return null;
    }
    OptimizationCandidates build(MetadataReader md){
        var type=md.types().getOrDefault(table,Map.of()).get(key);
        var text=md.textDomains().getOrDefault(table,Map.of()).get(key);
        if(!"varchar".equals(type) || !GroupedHaving.exactText(type,text))
            return new OptimizationCandidates(List.of(),List.of(new OptimizationCandidates.Skip(RULE,span,
                    Issue.GROUP_IN_UNPROVEN.name(),Issue.GROUP_IN_UNPROVEN.advice())));
        return AutomaticShape.choice(RULE,sql,span,0,"精确文本分组键 IN，保留原过滤条件、聚合标签与排序。");
    }
}
