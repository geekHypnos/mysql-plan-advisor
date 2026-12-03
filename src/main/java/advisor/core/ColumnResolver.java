package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.select.*;
import static advisor.core.QueryScope.*;
import static advisor.core.SelectGuard.list;

final class ColumnResolver {
    private final Map<String,Set<String>> schema;
    private final boolean sourceOnly;
    private final List<QueryFacts.Ref> refs=new ArrayList<>();
    private final List<QueryFacts.Predicate> predicates=new ArrayList<>();
    private final List<QueryFacts.Page> pages=new ArrayList<>();
    private final List<QueryFacts.Suffix> suffixes=new ArrayList<>();
    private final List<QueryFacts.OuterEdge> outerEdges=new ArrayList<>();
    private final List<QueryFacts.UsingKey> usingKeys=new ArrayList<>();
    private int nextBlock;
    private ColumnResolver(Map<String,Set<String>> schema,boolean sourceOnly){this.schema=schema;this.sourceOnly=sourceOnly;}
    static QueryFacts resolve(ParsedQuery q, Map<String,Set<String>> schema){
        return resolve(List.of(q),schema);
    }
    static QueryFacts resolve(List<ParsedQuery> branches,Map<String,Set<String>> schema){
        return new ColumnResolver(schema,false).facts(branches);
    }
    static QueryFacts inspectSources(ParsedQuery q){return new ColumnResolver(Map.of(),true).facts(List.of(q));}
    private QueryFacts facts(List<ParsedQuery> branches){
        for(var q:branches)block(q.ast(),null);
        return new QueryFacts(List.copyOf(refs),List.copyOf(predicates),List.copyOf(pages),List.copyOf(suffixes),List.copyOf(outerEdges),List.copyOf(usingKeys),nextBlock);
    }
    private void block(PlainSelect p,QueryScope outer){
        int id=nextBlock++;
        var out=p.getFromItem()==null?null:chain(p.getFromItem(),p.getJoins(),id,outer,p.getWhere());
        var scope=new QueryScope(id,out,outer);
        var aliases=new HashMap<String,Integer>();
        for(var item:p.getSelectItems()){
            walk(item.getExpression(),scope);
            if(item.getAlias()!=null)aliases.merge(item.getAlias().getName().toLowerCase(Locale.ROOT),1,Integer::sum);
        }
        predicate(p.getWhere(),scope,true,QueryFacts.Origin.WHERE,null);
        if(p.getLimit()!=null){
            Expression offset=p.getOffset()!=null?p.getOffset().getOffset():p.getLimit().getOffset();
            if(offset instanceof LongValue value)pages.add(new QueryFacts.Page(id,value));
        }
        boolean groupKeys=p.getGroupBy()==null || p.getGroupBy().getGroupByExpressionList().stream().allMatch(Column.class::isInstance);
        if(p.getGroupBy()!=null)for(var e:p.getGroupBy().getGroupByExpressionList()){
            if(e instanceof Column c){
                int count=c.getTable()==null?aliases.getOrDefault(c.getColumnName().toLowerCase(Locale.ROOT),0):0;
                if(sourceOnly && count>0){
                    // Without a dictionary an input column may shadow this alias.
                    refs.add(new QueryFacts.Ref(id,c,QueryFacts.Status.UNKNOWN,null));
                }else if(count>0){
                    // GROUP BY searches this block's input first. An alias takes precedence over
                    // an outer block, but not over an ambiguous or incompletely known local input.
                    var input=scope.local()==null?null:scope.local().find(c.getColumnName());
                    if(input==null)refs.add(new QueryFacts.Ref(id,c,count==1?QueryFacts.Status.PROJECTION:QueryFacts.Status.AMBIGUOUS,null));
                    else refs.add(new QueryFacts.Ref(id,c,input.status(),input.owner()));
                }else walk(c,scope);
                suffixes.add(new QueryFacts.Suffix(c,QueryFacts.Clause.GROUP,groupKeys));
            }
        }
        var order=list(p.getOrderByElements());
        boolean orderKeys=p.getGroupBy()==null && order.stream().allMatch(o->
                o.getExpression() instanceof Column c && (c.getTable()!=null || !aliases.containsKey(c.getColumnName().toLowerCase(Locale.ROOT)))) &&
                order.stream().map(o->!o.isAscDescPresent() || o.isAsc()).distinct().limit(2).count()<2;
        for(var o:order){
            if(o.getExpression() instanceof Column c && c.getTable()==null){
                int n=aliases.getOrDefault(c.getColumnName().toLowerCase(Locale.ROOT),0);
                if(n>0){refs.add(new QueryFacts.Ref(id,c,n==1?QueryFacts.Status.PROJECTION:QueryFacts.Status.AMBIGUOUS,null));continue;}
            }
            walk(o.getExpression(),scope);
            if(o.getExpression() instanceof Column c)suffixes.add(new QueryFacts.Suffix(c,QueryFacts.Clause.ORDER,orderKeys));
        }
    }
    private Output item(FromItem f,int id,QueryScope outer,Expression where){
        if(f instanceof ParenthesedFromItem g)return chain(g.getFromItem(),g.getJoins(),id,outer,where);
        String table=null;
        if(f instanceof Table t)table=t.getFullyQualifiedName();
        else if(f instanceof ParenthesedSelect q){block(q.getPlainSelect(),null);}
        String alias=QueryScope.visibleName(f);
        return new TableInstance(new QueryFacts.Owner(id,alias,table),table==null?null:schema.get(table),sourceOnly);
    }
    private Output chain(FromItem f,List<Join> joins,int id,QueryScope outer,Expression where){
        Output prefix=null, active=item(f,id,outer,where);
        for(var j:list(joins)){
            var right=item(j.getRightItem(),id,outer,where);
            if(j.isSimple()){prefix=concat(prefix,active);active=right;continue;}
            if(where!=null && (j.isLeft() || j.isRight()))outerEdges.add(new QueryFacts.OuterEdge(j,j.isLeft()?right:active,where));
            var on=new QueryScope(id,concat(active,right),outer);
            var lookup=j.isLeft() || j.isStraight()?right:j.isRight()?active:null;
            for(var e:j.getOnExpressions())predicate(e,on,true,QueryFacts.Origin.JOIN_ON,lookup);
            var using=new HashSet<String>();
            for(var c:list(j.getUsingColumns())){
                if(!using.add(c.getColumnName().toLowerCase(Locale.ROOT)))continue;
                usingKeys.add(new QueryFacts.UsingKey(operand(active,c,on),operand(right,c,on),lookup));
            }
            active=new Joined(active,right,using,j.isNatural());
        }
        return concat(prefix,active);
    }
    private QueryFacts.Ref operand(Output side,Column c,QueryScope on){
        var h=side.find(c.getColumnName());
        if(h==null || h.owner()==null || on.bind(h.owner().alias(),c.getColumnName()).owner()!=h.owner())return null;
        return new QueryFacts.Ref(on.block(),c,h.status(),h.owner());
    }
    private Output concat(Output a,Output b){return a==null?b:new Joined(a,b,Set.of(),false);}
    private void predicate(Expression e,QueryScope s,boolean conjunctive,QueryFacts.Origin origin,Output lookupSide){
        if(e instanceof net.sf.jsqlparser.expression.operators.conditional.AndExpression ||
           e instanceof net.sf.jsqlparser.expression.operators.conditional.OrExpression){
            var b=(BinaryExpression)e;boolean keep=conjunctive && !(e instanceof net.sf.jsqlparser.expression.operators.conditional.OrExpression);
            predicate(b.getLeftExpression(),s,keep,origin,lookupSide);predicate(b.getRightExpression(),s,keep,origin,lookupSide);
        }else if(e instanceof ParenthesedExpressionList<?> l){l.forEach(x->predicate(x,s,conjunctive,origin,lookupSide));}
        else{
            if(e!=null)
                predicates.add(new QueryFacts.Predicate(s.block(),e,conjunctive,origin,lookupSide));
            walk(e,s);
        }
    }
    private void walk(Expression e,QueryScope s){
        if(e instanceof Column c){
            // In a correlated subquery a bare name may fall through a local table
            // to an outer table. A syntactic source is not proof of that binding.
            var h=sourceOnly && (c.getColumnName().startsWith("\"") || s.parent()!=null && c.getTableName()==null)?QueryScope.UNKNOWN_HIT:s.bind(c.getTableName(),c.getColumnName());
            refs.add(new QueryFacts.Ref(s.block(),c,h.status(),h.owner()));
        }else if(e instanceof BinaryExpression b){walk(b.getLeftExpression(),s);walk(b.getRightExpression(),s);}
        else if(e instanceof InExpression in){
            walk(in.getLeftExpression(),s);
            if(in.getRightExpression() instanceof ParenthesedSelect sub)walk(sub,s);
        }
        else if(e instanceof Between between)walk(between.getLeftExpression(),s);
        else if(e instanceof IsNullExpression isNull)walk(isNull.getLeftExpression(),s);
        else if(e instanceof ExistsExpression x)walk(x.getRightExpression(),s);
        else if(e instanceof ParenthesedSelect p)block(p.getPlainSelect(),s);
        else if(e instanceof Function f && f.getParameters()!=null)f.getParameters().forEach(arg->walk(arg,s));
        else if(e instanceof ParenthesedExpressionList<?> l)l.forEach(arg->walk(arg,s));
    }
}
