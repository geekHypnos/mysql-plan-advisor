package advisor.core;

import java.math.BigInteger;
import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import static advisor.core.AutomaticShape.*;
import static advisor.core.AutomaticShape.Issue.*;

/** A single bound owner, direct integer keys and exact, nonnegative equalities only. */
final class GroupPush {
    static final String RULE="GROUP_KEYS_HAVING_PUSH";
    static final String ADVICE="只移动直接整数分组键，聚合条件保留在 HAVING。";
    private record Equality(String column,BigInteger value,Evidence.Span span){}
    private final ParsedQuery source;
    private final Set<String> inputs,labels;
    private final List<Equality> filters,movable;
    private final List<String> retained;

    static GroupPush match(ParsedQuery query){return new GroupPush(query);}
    private GroupPush(ParsedQuery query){
        source=query;
        var p=query.ast();
        if(p.getGroupBy()==null || p.getHaving()==null)throw new Invalid(NO_MOVABLE_GROUP_KEY);
        var bindings=ColumnResolver.groupBindings(query);
        var owner=p.getFromItem().getAlias().getName();
        var columns=new HashSet<String>();
        for(var ref:bindings.values()){
            var c=ref.node();
            if(ref.owner()==null || ref.owner().block()!=0 || !owner.equals(ref.owner().alias()) ||
                    c.getTable()==null || !owner.equals(c.getTable().getFullyQualifiedName()))
                throw new Invalid(HAVING_SCOPE_UNSAFE);
            columns.add(name(c));
        }
        inputs=Set.copyOf(columns);
        var group=p.getGroupBy().getGroupByExpressionList();
        int aggregates=p.getSelectItems().size()-group.size();
        if(group.isEmpty() || group.size()>3 || aggregates<1 || aggregates>3)throw new Invalid(AGGREGATE_UNSUPPORTED);
        var keys=new HashSet<String>();
        for(int i=0;i<group.size();i++){
            var item=p.getSelectItem(i);
            if(!(group.get(i) instanceof Column key) || item.getAlias()!=null ||
                    !(item.getExpression() instanceof Column col) || !name(key).equals(name(col)) || !keys.add(name(key)))
                throw new Invalid(HAVING_SCOPE_UNSAFE);
        }
        var aliases=new HashSet<String>();
        boolean star=false;
        for(int i=group.size();i<p.getSelectItems().size();i++){
            var item=p.getSelectItem(i);
            var a=item.getAlias();
            if(a==null || !a.isUseAs() || !aliases.add(a.getName().toLowerCase(Locale.ROOT)) ||
                    !(item.getExpression() instanceof Function f) || f.isDistinct())throw new Invalid(AGGREGATE_UNSUPPORTED);
            String agg=GroupedHaving.aggregateProjection(f);
            if("COUNT(*)".equals(agg))star=true;
            else if(agg==null || !(agg.startsWith("SUM(") || agg.startsWith("COUNT(")))throw new Invalid(AGGREGATE_UNSUPPORTED);
        }
        labels=Set.copyOf(aliases);
        if(!Collections.disjoint(labels,inputs))throw new Invalid(AGGREGATE_UNSUPPORTED);
        var where=terms(p.getWhere());
        var having=terms(p.getHaving());
        if(where.size()>3 || having.size()>4)throw new Invalid(HAVING_SCOPE_UNSAFE);
        filters=where.stream().map(this::equality).toList();
        var move=new ArrayList<Equality>();
        var keep=new ArrayList<String>();
        for(var term:having){
            if(term instanceof GreaterThanEquals g && star && "COUNT(*)".equals(GroupedHaving.aggregateProjection(g.getLeftExpression()))){
                if(integer(g.getRightExpression()).bitLength()>63)throw new Invalid(GROUP_DOMAIN_UNPROVEN);
                keep.add(raw(source.extent(term)));
            }else{
                var eq=equality(term);
                if(!keys.contains(eq.column()))throw new Invalid(HAVING_SCOPE_UNSAFE);
                move.add(eq);
            }
        }
        if(move.isEmpty())throw new Invalid(NO_MOVABLE_GROUP_KEY);
        movable=List.copyOf(move);
        retained=List.copyOf(keep);
    }
    private static String name(Column c){return SelectGuard.id(c.getColumnName()).toLowerCase(Locale.ROOT);}
    private static List<Expression> terms(Expression e){
        var parts=new ArrayList<Expression>();
        if(e!=null)GroupedHaving.conjuncts(e,parts);
        parts.replaceAll(t->{
            while(t instanceof ParenthesedExpressionList<?> l && l.size()==1)t=l.getFirst();
            return t;
        });
        return parts;
    }
    private static BigInteger integer(Expression e){
        return ConstantFilter.integer(e).orElseThrow(()->new Invalid(GROUP_DOMAIN_UNPROVEN));
    }
    private String raw(Evidence.Span span){return source.sql().substring(span.start(),span.end());}
    private Equality equality(Expression term){
        if(!(term instanceof EqualsTo eq) || !(eq.getLeftExpression() instanceof Column c))throw new Invalid(HAVING_SCOPE_UNSAFE);
        return new Equality(name(c),integer(eq.getRightExpression()),source.extent(term));
    }
    Issue prove(CreateTable ddl){
        for(var col:ddl.getColumnDefinitions())
            if(labels.contains(TableUniqueness.unquote(col.getColumnName()).toLowerCase(Locale.ROOT)))return GROUP_DOMAIN_UNPROVEN;
        var widths=new HashMap<String,Integer>();
        for(String input:inputs){
            var type=TableUniqueness.integerDomain(ddl,input);
            if(type==null)return GROUP_DOMAIN_UNPROVEN;
            int bits=switch(type.replace(" UNSIGNED","")){
                case "TINYINT" -> 8;
                case "SMALLINT" -> 16;
                case "MEDIUMINT" -> 24;
                case "INT" -> 32;
                case "BIGINT" -> 64;
                default -> 0;
            };
            widths.put(input,type.endsWith(" UNSIGNED")?bits:bits-1);
        }
        for(var list:List.of(filters,movable))for(var eq:list)
            if(eq.value().bitLength()>widths.get(eq.column()))return GROUP_DOMAIN_UNPROVEN;
        return null;
    }
    static OptimizationCandidates skip(Issue issue,Evidence.Span... spans){
        var skips=new ArrayList<OptimizationCandidates.Skip>();
        if(spans.length==0)skips.add(new OptimizationCandidates.Skip(RULE,null,issue.name(),issue.advice()));
        for(var span:spans)skips.add(new OptimizationCandidates.Skip(RULE,span,issue.name(),issue.advice()));
        return new OptimizationCandidates(List.of(),skips);
    }
    OptimizationCandidates build(){
        // Only after type proof. The sole bound owner makes normalized column names local identities.
        var seen=new HashMap<String,Equality>();
        var append=new ArrayList<Equality>();
        for(var list:List.of(filters,movable))for(var eq:list){
            var first=seen.putIfAbsent(eq.column(),eq);
            if(first!=null && !first.value().equals(eq.value()))return skip(GROUP_FILTER_CONFLICT,first.span(),eq.span());
            if(first==null && list==movable)append.add(eq);
        }
        if(append.isEmpty())return skip(GROUP_FILTER_REDUNDANT,movable.stream().map(Equality::span).toArray(Evidence.Span[]::new));
        var b=GroupedHaving.boundaries(source.sql(),source.ast());
        if(b.group()<0 || b.having()<=b.group())throw new Invalid(HAVING_SCOPE_UNSAFE);
        var additions=append.stream().map(eq->"("+raw(eq.span())+")").toList();
        String sql=GroupedHaving.splice(source.sql(),source.ast(),b.group(),b.having(),b.end(),additions,retained);
        verify(sql,append);
        var edits=movable.stream().map(e->new OptimizationCandidates.Edit(RULE,0,e.span())).toList();
        return new OptimizationCandidates(List.of(new OptimizationCandidates.Choice("C1",sql,edits,List.of(ADVICE))),List.of());
    }

    // Reparse the emitted text independently; compare every clause, not just the physical table.
    private void verify(String sql,List<Equality> append){
        if(sql.length()>10000 || SelectGuard.tokens(sql).size()>512)throw new Invalid(HAVING_SCOPE_UNSAFE);
        var target=SelectGuard.parseGroupPush(sql);
        var p=source.ast();
        var t=target.ast();
        var expected=new ArrayList<>(filters);
        expected.addAll(append);
        if(!p.getFromItem().toString().equals(t.getFromItem().toString()) || !SelectGuard.list(t.getJoins()).isEmpty() ||
                !p.getSelectItems().toString().equals(t.getSelectItems().toString()) ||
                !p.getGroupBy().toString().equals(String.valueOf(t.getGroupBy())) ||
                t.getOrderByElements()!=null || t.getLimit()!=null || t.getOffset()!=null ||
                !fragments(target,t.getWhere()).equals(expected.stream().map(eq->raw(eq.span())).toList()) ||
                !fragments(target,t.getHaving()).equals(retained))
            throw new Invalid(HAVING_SCOPE_UNSAFE);
    }
    private static List<String> fragments(ParsedQuery target,Expression predicate){
        return terms(predicate).stream().map(target::extent)
                .map(span->target.sql().substring(span.start(),span.end())).toList();
    }
}
