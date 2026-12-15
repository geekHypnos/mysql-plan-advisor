package advisor.core;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigInteger;
import java.util.*;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.select.*;
import static java.util.stream.Collectors.joining;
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

    private static final String RULE="COMPOSITE_DEFERRED_PAGE";
    OptimizationCandidates alternatives(Proof proof,JsonNode plan){
        if(proof==null)throw unsupported();
        if(plan!=null && covered(proof.definition(),plan))
            return new OptimizationCandidates(List.of(),List.of(new OptimizationCandidates.Skip(RULE,orderSpan,
                    "ALREADY_COVERED","原计划按覆盖索引直接取页，无需额外排序。")));
        var edits=List.of(new OptimizationCandidates.Edit(RULE,0,orderSpan),new OptimizationCandidates.Edit(RULE,0,limitSpan));
        var choice=new OptimizationCandidates.Choice("C1",build(proof.keys()),edits,
                List.of("完整非空整数唯一键保证全序；无匹配索引时关注额外排序及回表成本。"));
        return new OptimizationCandidates(List.of(choice),List.of());
    }
    /** Unknown ordering, prefix parts or implicit clustered columns never justify skipping a trial. */
    private boolean covered(CreateTable ddl,JsonNode plan){
        var block=plan.path("query_block");
        var ordering=block.path("ordering_operation");
        var access=ordering.path("table");
        if(!JsonPlanParser.onlyChild(plan,"query_block") || !JsonPlanParser.onlyChild(block,"ordering_operation") ||
                !JsonPlanParser.onlyChild(ordering,"table") || !JsonPlanParser.onlyChild(access,null))return false;
        if(access.has("backward_index_scan") && !access.path("backward_index_scan").isBoolean())return false;
        if(!ordering.path("using_filesort").isBoolean() ||
                !access.path("using_index").booleanValue() || !"index".equals(access.path("access_type").textValue()) ||
                !alias.equals(access.path("table_name").textValue()) || !access.path("key").isTextual())return false;
        for(var node:List.of(block,ordering,access))
            if(node.path("using_temporary_table").asBoolean() || node.path("using_filesort").asBoolean())return false;
        String key=access.path("key").textValue();
        for(var index:list(ddl.getIndexes())){
            String name="PRIMARY KEY".equalsIgnoreCase(index.getType())?"PRIMARY":TableUniqueness.unquote(index.getName());
            if(!name.equals(key))continue;
            var parts=list(index.getColumns());
            if(parts.size()<order.size())return false;
            var explicit=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            boolean backward=access.path("backward_index_scan").booleanValue();
            for(int i=0;i<parts.size();i++){
                var part=parts.get(i);
                String column=TableUniqueness.unquote(part.getColumnName());
                var params=list(part.getParams());
                if(!column.matches("[A-Za-z_][A-Za-z_0-9]*") || params.size()>1)return false;
                String dir=params.isEmpty()?"ASC":params.getFirst().toUpperCase(Locale.ROOT);
                if(!dir.equals("ASC") && !dir.equals("DESC"))return false;
                if(i<order.size() && (!order.get(i).column().equalsIgnoreCase(column) ||
                        order.get(i).asc()!=(dir.equals("ASC")^backward)))return false;
                explicit.add(column);
            }
            return explicit.containsAll(projection);
        }
        return false;
    }

    private String sort(String owner){
        return order.stream().map(s->owner+"."+s.column()+(s.asc()?" ASC":" DESC")).collect(joining(", "));
    }
    private static String columns(String owner,List<String> names){
        return names.stream().map(n->owner+"."+n).collect(joining(", "));
    }
    private String build(List<String> keys){
        String edges=keys.stream().map(k->"mpa_row."+k+" = mpa_keys."+k).collect(joining(" AND "));
        String sql="SELECT "+columns("mpa_row",projection)+" FROM "+table+" mpa_row INNER JOIN (SELECT "+
                columns("mpa_src",keys)+" FROM "+table+" mpa_src ORDER BY "+sort("mpa_src")+" LIMIT "+offset+", "+size+
                ") mpa_keys ON "+edges+" ORDER BY "+sort("mpa_row");
        var outer=parseForAnalysis(sql).ast();
        if(!validBlock(outer,"mpa_row",projection) || outer.getLimit()!=null || list(outer.getJoins()).size()!=1)throw unsupported();
        var join=outer.getJoins().getFirst();
        if(!join.isInner() || join.getOnExpressions().size()!=1 || !join.getOnExpressions().iterator().next().toString().equals(edges) ||
                !(join.getRightItem() instanceof ParenthesedSelect derived) || derived.getAlias()==null ||
                !"mpa_keys".equals(derived.getAlias().getName()) || !(derived.getSelect() instanceof PlainSelect inner) ||
                !validBlock(inner,"mpa_src",keys) || !list(inner.getJoins()).isEmpty() || inner.getLimit()==null ||
                !String.valueOf(offset).equals(String.valueOf(inner.getLimit().getOffset())) ||
                !String.valueOf(size).equals(String.valueOf(inner.getLimit().getRowCount())))throw unsupported();
        return sql;
    }
    private boolean validBlock(PlainSelect block,String owner,List<String> projected){
        return block.getFromItem().toString().equals(table+" "+owner) && block.getWhere()==null &&
                block.getDistinct()==null && block.getGroupBy()==null && block.getHaving()==null && block.getOffset()==null &&
                block.getSelectItems().stream().map(Object::toString).collect(joining(", ")).equals(columns(owner,projected)) &&
                list(block.getOrderByElements()).stream().map(Object::toString).collect(joining(", ")).equals(sort(owner));
    }
}
