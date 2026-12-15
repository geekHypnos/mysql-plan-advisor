package advisor.core;

import java.math.BigInteger;
import java.util.*;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import static advisor.core.AutomaticShape.*;
import static advisor.core.SelectGuard.*;

/** One explicit source binding. A complete non-null key proves order, not access cost. */
record CompositePage(String table,String alias,List<String> projection,List<Sort> order,
                     int offset,int size,Evidence.Span orderSpan,Evidence.Span limitSpan) {
    record Sort(String column,boolean asc,Evidence.Span span){}
    record Proof(CreateTable definition,List<String> keys){}

    static CompositePage match(ParsedQuery query){
        var q=query.ast();
        if(q.getWhere()!=null)throw new Invalid(Issue.PAGE_FILTER_UNSUPPORTED);
        if(!(q.getFromItem() instanceof Table t) || t.getSchemaName()!=null || t.getAlias()==null ||
                !list(q.getJoins()).isEmpty() || q.getGroupBy()!=null || q.getHaving()!=null || q.getDistinct()!=null ||
                q.getSelectItems().size()>8)throw unsupported();
        String alias=id(t.getAlias().getName());
        if(Set.of("MPA_ROW","MPA_KEYS","MPA_SRC").contains(alias.toUpperCase(Locale.ROOT)))
            throw new Invalid(Issue.ALIAS_NOT_VISIBLE);
        var projection=q.getSelectItems().stream().map(i->{
            if(i.getAlias()!=null)throw unsupported();
            return column(i.getExpression(),alias);
        }).toList();
        var terms=list(q.getOrderByElements());
        if(terms.size()<2 || terms.size()>4)throw new Invalid(Issue.ORDER_NOT_TOTAL);
        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var sorts=new ArrayList<Sort>();
        for(var term:terms){
            var e=term.getExpression();
            String name=column(e,alias);
            if(!names.add(name))throw new Invalid(Issue.ORDER_NOT_TOTAL);
            var span=query.extent(e);
            int end=term.isAscDescPresent()?e.getASTNode().jjtGetLastToken().next.absoluteEnd-1:span.end();
            sorts.add(new Sort(name,term.isAsc(),new Evidence.Span(span.start(),end)));
        }
        var limit=q.getLimit();
        if(limit==null || limit.getOffset()==null || q.getOffset()!=null)throw new Invalid(Issue.PAGE_LIMIT_OUT_OF_RANGE);
        return new CompositePage(id(t.getName()),alias,projection,List.copyOf(sorts),
                bounded(limit.getOffset(),1000,10000000),bounded(limit.getRowCount(),1,10000),
                query.orderByEvidence().orElseThrow(SelectGuard::unsupported).span(),ParsedQuery.span(limit));
    }
    private static int bounded(Expression literal,int min,int max){
        var value=new BigInteger(literal.toString());
        if(value.compareTo(BigInteger.valueOf(min))<0 || value.compareTo(BigInteger.valueOf(max))>0)
            throw new Invalid(Issue.PAGE_LIMIT_OUT_OF_RANGE);
        return value.intValueExact();
    }
    private static String column(Expression expression,String alias){
        if(!(expression instanceof Column c) || c.getTable()==null || !alias.equals(c.getTable().getFullyQualifiedName()))
            throw new Invalid(Issue.COLUMN_NOT_BOUND);
        return id(c.getColumnName());
    }
    Proof prove(CreateTable ddl){
        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for(var sort:order){
            if(!TableUniqueness.integer(ddl,sort.column(),true))throw new Invalid(Issue.ORDER_DOMAIN_UNPROVEN);
            names.add(sort.column());
        }
        var key=TableUniqueness.keys(ddl).stream()
                .filter(k->k.columns().size()<=3 && names.containsAll(k.columns()))
                .min(Comparator.comparing(TableUniqueness.Key::primary).reversed()
                        .thenComparingInt(k->k.columns().size())
                        .thenComparing(k->String.join(",",k.columns())))
                .orElseThrow(()->new Invalid(Issue.ORDER_NOT_TOTAL));
        return new Proof(ddl,key.columns());
    }
}
