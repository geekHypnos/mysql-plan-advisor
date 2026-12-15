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
    private final List<AnalysisReport.IndexSuffixOmission> shapeOmissions=new ArrayList<>();
    // Separate proof for fixed index advice, never promote a derived reference to a base binding.
    private final Map<Column,QueryFacts.Ref> derivedPeers=new IdentityHashMap<>();
    private final List<QueryFacts.Ref> derivedGroups=new ArrayList<>();
    private final Map<QueryFacts.Owner,Map<String,QueryFacts.Ref>> projected=new IdentityHashMap<>();
    private final Map<QueryFacts.Owner,TableInstance> transparent=new IdentityHashMap<>();
    private boolean bindHaving;
    static Map<Column,QueryFacts.Ref> groupBindings(ParsedQuery query){
        var resolver=new ColumnResolver(Map.of(),true);
        resolver.bindHaving=true;
        return resolver.facts(List.of(query)).bindings();
    }
    private int nextBlock,nextJoin;
    private ColumnResolver(Map<String,Set<String>> schema,boolean sourceOnly){this.schema=schema;this.sourceOnly=sourceOnly;}
    static QueryFacts resolve(ParsedQuery q, Map<String,Set<String>> schema){
        return resolve(List.of(q),schema);
    }
    static QueryFacts resolve(List<ParsedQuery> branches,Map<String,Set<String>> schema){
        return new ColumnResolver(schema,false).facts(branches);
    }
    static QueryFacts inspectSources(ParsedQuery q){return inspectSources(List.of(q));}
    static QueryFacts inspectSources(List<ParsedQuery> branches){return new ColumnResolver(Map.of(),true).facts(branches);}
    private QueryFacts facts(List<ParsedQuery> branches){
        var roots=new HashSet<Integer>();
        for(var q:branches){roots.add(nextBlock);block(q.ast(),null);}
        return new QueryFacts(List.copyOf(refs),Collections.unmodifiableMap(derivedPeers),List.copyOf(derivedGroups),List.copyOf(predicates),List.copyOf(pages),List.copyOf(suffixes),List.copyOf(outerEdges),List.copyOf(usingKeys),List.copyOf(shapeOmissions),nextBlock,Set.copyOf(roots));
    }
    private Output block(PlainSelect p,QueryScope outer){
        int id=nextBlock++;
        var out=p.getFromItem()==null?null:chain(p.getFromItem(),p.getJoins(),id,outer,p.getWhere());
        var scope=new QueryScope(id,out,outer);
        var aliases=new HashMap<String,Integer>();
        var directAliases=new HashMap<String,Column>();var outputNames=new HashSet<String>();var duplicates=new HashSet<String>();
        boolean star=false;
        for(var item:p.getSelectItems()){
            walk(item.getExpression(),scope);
            var source=item.getExpression() instanceof Column c?c:null;
            String name=item.getAlias()!=null?item.getAlias().getName():source==null?null:source.getColumnName();
            if(name!=null){
                name=name.toLowerCase(Locale.ROOT);
                if(!outputNames.add(name))duplicates.add(name);
                if(item.getAlias()!=null){
                    aliases.merge(name,1,Integer::sum);
                    if(source!=null)directAliases.put(name,source);
                }
            }
            if(item.getExpression() instanceof AllColumns)star=true;
        }
        // A wildcard can introduce another output with the same label. Do not
        // infer lineage for it; nor for duplicate aliases or expression projections.
        if(star)directAliases.clear();else duplicates.forEach(directAliases::remove);
        predicate(p.getWhere(),scope,true,0,null);
        if(bindHaving)walk(p.getHaving(),scope);
        if(p.getLimit()!=null){
            Expression offset=p.getOffset()!=null?p.getOffset().getOffset():p.getLimit().getOffset();
            if(offset instanceof LongValue value)pages.add(new QueryFacts.Page(id,value));
        }
        boolean groupKeys=p.getGroupBy()==null || p.getGroupBy().getGroupByExpressionList().stream().allMatch(Column.class::isInstance);
        if(!groupKeys)shapeOmissions.add(new AnalysisReport.IndexSuffixOmission(id,"GROUP","EXPRESSION_KEY"));
        if(p.getGroupBy()!=null)for(var e:p.getGroupBy().getGroupByExpressionList()){
            if(e instanceof Column c){
                int count=c.getTable()==null?aliases.getOrDefault(c.getColumnName().toLowerCase(Locale.ROOT),0):0;
                Column proof=c;
                if(sourceOnly && count>0){
                    // Without a dictionary an input column may shadow this alias.
                    refs.add(new QueryFacts.Ref(id,c,QueryFacts.Status.UNKNOWN,null));
                }else if(count>0){
                    // GROUP BY searches this block's input first. An alias takes precedence over
                    // an outer block, but not over an ambiguous or incompletely known local input.
                    var input=scope.local()==null?null:scope.local().find(c.getColumnName());
                    if(input==null){
                        refs.add(new QueryFacts.Ref(id,c,count==1?QueryFacts.Status.PROJECTION:QueryFacts.Status.AMBIGUOUS,null));
                        proof=directAliases.get(c.getColumnName().toLowerCase(Locale.ROOT));
                    }
                    else refs.add(new QueryFacts.Ref(id,c,input.status(),input.owner()));
                }else walk(c,scope);
                suffixes.add(new QueryFacts.Suffix(c,QueryFacts.Clause.GROUP,groupKeys,proof));
            }
        }
        var order=list(p.getOrderByElements());
        String orderReason=p.getGroupBy()!=null?"GROUP_TAKES_PRECEDENCE":
                order.stream().anyMatch(o->!(o.getExpression() instanceof Column))?"EXPRESSION_KEY":
                order.stream().map(o->(Column)o.getExpression()).anyMatch(c->c.getTable()==null && aliases.containsKey(c.getColumnName().toLowerCase(Locale.ROOT)))?"PROJECTION_ALIAS":
                order.stream().map(o->!o.isAscDescPresent() || o.isAsc()).distinct().limit(2).count()>1?"MIXED_SORT_DIRECTIONS":null;
        boolean orderKeys=orderReason==null;
        if(!order.isEmpty() && !orderKeys)shapeOmissions.add(new AnalysisReport.IndexSuffixOmission(id,"ORDER",orderReason));
        for(var o:order){
            if(o.getExpression() instanceof Column c && c.getTable()==null){
                int n=aliases.getOrDefault(c.getColumnName().toLowerCase(Locale.ROOT),0);
                if(n>0){
                    refs.add(new QueryFacts.Ref(id,c,n==1?QueryFacts.Status.PROJECTION:QueryFacts.Status.AMBIGUOUS,null));
                    suffixes.add(new QueryFacts.Suffix(c,QueryFacts.Clause.ORDER,false,directAliases.get(c.getColumnName().toLowerCase(Locale.ROOT))));
                    continue;
                }
            }
            walk(o.getExpression(),scope);
            if(o.getExpression() instanceof Column c)suffixes.add(new QueryFacts.Suffix(c,QueryFacts.Clause.ORDER,orderKeys));
        }
        if(groupKeys && p.getGroupBy()!=null && out instanceof TableInstance d && transparent.containsKey(d.owner())){
            var base=transparent.get(d.owner());
            var keys=new ArrayList<QueryFacts.Ref>();
            for(var e:p.getGroupBy().getGroupByExpressionList()){
                var c=(Column)e;
                if(c.getTableName()!=null && !c.getTableName().equals(d.owner().alias()))break;
                var hit=base.find(c.getColumnName());
                if(hit==null || hit.status()!=QueryFacts.Status.BOUND)break;
                keys.add(new QueryFacts.Ref(base.owner().block(),c,hit.status(),base.owner()));
            }
            if(keys.size()==p.getGroupBy().getGroupByExpressionList().size())derivedGroups.addAll(keys);
        }
        return out;
    }
    private Output item(FromItem f,int id,QueryScope outer,Expression where){
        if(f instanceof ParenthesedFromItem g)return chain(g.getFromItem(),g.getJoins(),id,outer,where);
        String table=null;
        if(f instanceof Table t)table=t.getFullyQualifiedName();
        else if(f instanceof ParenthesedSelect q){
            var inner=q.getPlainSelect();var input=block(inner,null);
            var owner=new QueryFacts.Owner(id,QueryScope.visibleName(f),null);
            if(!sourceOnly && input instanceof TableInstance base && base.owner().table()!=null && inner.getGroupBy()==null && inner.getHaving()==null){
                if(inner.getSelectItems().size()==1 && inner.getSelectItem(0).getExpression().getClass()==AllColumns.class
                        && inner.getLimit()==null && inner.getDistinct()==null)transparent.put(owner,base);
                var outputs=new TreeMap<String,QueryFacts.Ref>(String.CASE_INSENSITIVE_ORDER);
                for(var item:inner.getSelectItems()){
                    if(!(item.getExpression() instanceof Column c) || c.getTableName()!=null && !c.getTableName().equals(base.owner().alias())){
                        outputs.clear();break;
                    }
                    var hit=base.find(c.getColumnName());
                    String name=item.getAlias()==null?c.getColumnName():item.getAlias().getName();
                    if(hit==null || hit.status()!=QueryFacts.Status.BOUND || outputs.containsKey(name)){outputs.clear();break;}
                    outputs.put(name,new QueryFacts.Ref(base.owner().block(),c,hit.status(),base.owner()));
                }
                if(!outputs.isEmpty())projected.put(owner,outputs);
            }
            return new TableInstance(owner,null);
        }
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
            // Zero denotes WHERE. Capture this edge before descending into nested queries.
            int joinId=++nextJoin;
            for(var e:j.getOnExpressions())predicate(e,on,true,joinId,lookup);
            var using=new HashSet<String>();
            for(var c:list(j.getUsingColumns())){
                if(!using.add(c.getColumnName().toLowerCase(Locale.ROOT)))continue;
                usingKeys.add(new QueryFacts.UsingKey(operand(active,c,on),operand(right,c,on),joinId,lookup));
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
    private void predicate(Expression e,QueryScope s,boolean conjunctive,int joinId,Output lookupSide){
        if(e instanceof net.sf.jsqlparser.expression.operators.conditional.AndExpression ||
           e instanceof net.sf.jsqlparser.expression.operators.conditional.OrExpression){
            var b=(BinaryExpression)e;boolean keep=conjunctive && !(e instanceof net.sf.jsqlparser.expression.operators.conditional.OrExpression);
            predicate(b.getLeftExpression(),s,keep,joinId,lookupSide);predicate(b.getRightExpression(),s,keep,joinId,lookupSide);
        }else if(e instanceof ParenthesedExpressionList<?> l){l.forEach(x->predicate(x,s,conjunctive,joinId,lookupSide));}
        else{
            if(e!=null)
                predicates.add(new QueryFacts.Predicate(s.block(),e,conjunctive,joinId,lookupSide));
            walk(e,s);
        }
    }
    private QueryFacts.Ref projection(Output local,Column c){
        if(local instanceof Joined j){
            var l=j.left().qualified(c.getTableName(),c.getColumnName());
            var r=j.right().qualified(c.getTableName(),c.getColumnName());
            if((l==null)==(r==null))return null;
            return projection(l==null?j.right():j.left(),c);
        }
        var source=(TableInstance)local;
        var columns=projected.get(source.owner());
        return columns!=null && c.getTableName().equals(source.owner().alias())?columns.get(c.getColumnName()):null;
    }
    private void walk(Expression e,QueryScope s){
        if(e instanceof Column c){
            // In a correlated subquery a bare name may fall through a local table
            // to an outer table. A syntactic source is not proof of that binding.
            var h=sourceOnly && (c.getColumnName().startsWith("\"") || s.parent()!=null && c.getTableName()==null)?QueryScope.UNKNOWN_HIT:s.bind(c.getTableName(),c.getColumnName());
            if(!projected.isEmpty() && c.getTableName()!=null && s.local()!=null){
                var peer=projection(s.local(),c);
                if(peer!=null)derivedPeers.put(c,peer);
            }
            refs.add(new QueryFacts.Ref(s.block(),c,h.status(),h.owner()));
        }else if(e instanceof BinaryExpression b){walk(b.getLeftExpression(),s);walk(b.getRightExpression(),s);}
        else if(e instanceof InExpression in){
            walk(in.getLeftExpression(),s);
            if(in.getRightExpression() instanceof ParenthesedSelect sub)walk(sub,s);
        }
        else if(e instanceof Between between)walk(between.getLeftExpression(),s);
        else if(e instanceof IsBooleanExpression b)walk(b.getLeftExpression(),s);
        else if(e instanceof IsNullExpression isNull)walk(isNull.getLeftExpression(),s);
        else if(e instanceof ExistsExpression x)walk(x.getRightExpression(),s);
        else if(e instanceof ParenthesedSelect p)block(p.getPlainSelect(),s);
        else if(e instanceof Function f && f.getParameters()!=null)f.getParameters().forEach(arg->walk(arg,s));
        else if(e instanceof ParenthesedExpressionList<?> l)l.forEach(arg->walk(arg,s));
    }
}
