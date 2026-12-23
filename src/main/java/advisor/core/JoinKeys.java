package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.select.*;
import static advisor.core.AutomaticShape.*;
import static advisor.core.SelectGuard.*;

/** Narrow the existing OR matcher to one complete WHERE region on a proven inner-join tree. */
final class JoinKeys {
    private record Edge(QueryFacts.Ref prior,QueryFacts.Ref added){}
    private record Filter(QueryFacts.Ref ref,Expression literal){}
    private final ParsedQuery query;
    private final Map<String,Set<String>> refs=new LinkedHashMap<>();
    private final Map<Column,QueryFacts.Ref> bindings;
    private final List<Edge> edges=new ArrayList<>();
    private final List<Filter> filters=new ArrayList<>();
    private final OrToIn region;

    JoinKeys(ParsedQuery query){
        this.query=query;
        var p=query.ast();
        require(p.getSelectItems().size()<=8 && p.getWhere()!=null && p.getDistinct()==null &&
                p.getLimit()==null && p.getOffset()==null && p.getOrderByElements()==null &&
                p.getGroupBy()==null && p.getHaving()==null && list(p.getJoins()).size()>=1 && p.getJoins().size()<=2);
        var facts=ColumnResolver.inspectSources(query);
        bindings=facts.bindings();
        var aliases=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        register(p.getFromItem(),aliases);
        for(var j:p.getJoins()){
            require(!j.isSimple() && !j.isNatural() && !j.isLeft() && !j.isRight() && !j.isOuter() && !j.isCross()
                    && list(j.getUsingColumns()).isEmpty() && j.getOnExpressions().size()==1);
            String added=register(j.getRightItem(),aliases);
            checkEdge(j.getOnExpressions().iterator().next(),added);
        }
        for(var item:p.getSelectItems())bound(item.getExpression());
        var regions=OrToIn.match(query,facts,bindings);
        require(regions.size()==1);
        region=regions.getFirst();
        // The preview also permits IN, NULL, partial groups and multiple columns. Every
        // disjunct here must instead be a single equality belonging to this one region.
        int extra=0;
        for(var f:facts.predicates()){
            if(f.origin()!=QueryFacts.Origin.WHERE)continue;
            require(f.expression() instanceof EqualsTo);
            var eq=(EqualsTo)f.expression();
            boolean reverse=eq.getRightExpression() instanceof Column;
            var col=bound(reverse?eq.getRightExpression():eq.getLeftExpression());
            var value=reverse?eq.getLeftExpression():eq.getRightExpression();
            require(ConstantFilter.integer(value).isPresent());
            if(f.conjunctive())extra++;
            filters.add(new Filter(col,value));
        }
        require(extra<=2 && filters.size()==region.terms().size()+extra);
        var first=region.terms().getFirst().ref();
        for(var t:region.terms())require(first.owner().equals(t.ref().owner()) &&
                first.node().getColumnName().equalsIgnoreCase(t.ref().node().getColumnName()));
    }
    private static void require(boolean ok){if(!ok)throw new Invalid(Issue.SHAPE_UNSUPPORTED);}
    Map<String,Set<String>> refs(){return refs;}
    private String register(FromItem source,Set<String> aliases){
        require(source instanceof Table t && t.getSchemaName()==null && t.getAlias()!=null);
        var t=(Table)source;
        String name=id(t.getName()),alias=id(t.getAlias().getName());
        require(refs.keySet().stream().noneMatch(name::equalsIgnoreCase));
        if(!aliases.add(alias) || alias.equalsIgnoreCase("mpa_keys"))throw new Invalid(Issue.ALIAS_NOT_VISIBLE);
        refs.put(name,new HashSet<>());
        return alias;
    }
    private QueryFacts.Ref bound(Expression e){
        if(!(e instanceof Column c) || c.getTable()==null)throw new Invalid(Issue.COLUMN_NOT_BOUND);
        var ref=bindings.get(c);
        if(ref==null || ref.owner()==null || !ref.owner().alias().equals(c.getTable().getFullyQualifiedName()) ||
                !refs.containsKey(ref.owner().table()))throw new Invalid(Issue.ALIAS_NOT_VISIBLE);
        refs.get(ref.owner().table()).add(id(c.getColumnName()));
        return ref;
    }
    private void checkEdge(Expression on,String added){
        var terms=new ArrayList<Expression>();
        MembershipJoin.conjuncts(on,terms);
        require(terms.size()<=2);
        var used=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        String prior=null;
        for(var term:terms){
            require(term instanceof EqualsTo);
            var eq=(EqualsTo)term;
            var a=bound(eq.getLeftExpression());
            var b=bound(eq.getRightExpression());
            if(a.owner().alias().equals(added)){var tmp=a;a=b;b=tmp;}
            require(!a.owner().alias().equals(added) && b.owner().alias().equals(added));
            require(used.add(a.node().getFullyQualifiedName()) && used.add(b.node().getFullyQualifiedName()));
            require(prior==null || prior.equals(a.owner().alias()));
            prior=a.owner().alias();
            edges.add(new Edge(a,b));
        }
    }
    private static String domain(Map<String,CreateTable> tables,QueryFacts.Ref ref){
        return TableUniqueness.integerDomain(tables.get(ref.owner().table()),ref.node().getColumnName());
    }
    Issue prove(Map<String,CreateTable> tables){
        for(var e:edges){
            var type=domain(tables,e.prior());
            if(type==null || !type.equals(domain(tables,e.added())))return Issue.KEY_DOMAIN_MISMATCH;
        }
        for(var f:filters)if(!TableUniqueness.fits(tables.get(f.ref().owner().table()),f.ref().node().getColumnName(),f.literal()))
            return Issue.FILTER_DOMAIN_UNPROVEN;
        return null;
    }
    OptimizationCandidates build(SqlRules.Matches matches,MetadataReader md){
        require(matches.ranges().isEmpty() && matches.orToIn().size()==1);
        var bound=matches.orToIn().getFirst();
        require(bound.predicate().span().equals(region.predicate().span()) && bound.terms().size()==region.terms().size());
        for(int i=0;i<bound.terms().size();i++){
            var a=bound.terms().get(i).ref();var b=region.terms().get(i).ref();
            require(a.node()==b.node() && b.owner().equals(a.owner()));
        }
        var candidate=bound.candidate(query,md,new ArrayList<>()).orElseThrow(()->new Invalid(Issue.COLUMN_NOT_BOUND));
        verify(candidate.candidateSql());
        var edit=new OptimizationCandidates.Edit(candidate.ruleCode(),candidate.blockId(),candidate.sourceSpan());
        return new OptimizationCandidates(List.of(new OptimizationCandidates.Choice("C1",candidate.candidateSql(),
                List.of(edit),candidate.preconditions())),List.of());
    }
    void verify(String sql){
        var span=region.predicate().span();
        require(sql.startsWith(query.sql().substring(0,span.start())) && sql.endsWith(query.sql().substring(span.end())));
        var source=query.ast();
        var target=parseForAnalysis(sql).ast();
        require(target.getDistinct()==null && target.getLimit()==null && target.getOffset()==null &&
                target.getGroupBy()==null && target.getHaving()==null && target.getOrderByElements()==null &&
                source.getSelectItems().toString().equals(target.getSelectItems().toString()) &&
                source.getFromItem().toString().equals(String.valueOf(target.getFromItem())) &&
                source.getJoins().toString().equals(String.valueOf(target.getJoins())));
        var original=new ArrayList<Expression>();var rewritten=new ArrayList<Expression>();
        MembershipJoin.conjuncts(source.getWhere(),original);
        MembershipJoin.conjuncts(target.getWhere(),rewritten);
        require(original.size()==rewritten.size());
        int replaced=0;
        for(int i=0;i<original.size();i++){
            var before=original.get(i);var after=rewritten.get(i);
            if(before instanceof OrExpression){
                replaced++;
                var key=region.terms().getFirst().ref().node();
                require(after instanceof InExpression in && !in.isNot() && key.toString().equals(in.getLeftExpression().toString())
                        && in.getRightExpression() instanceof ParenthesedExpressionList<?> list &&
                        list.stream().map(Object::toString).toList().equals(region.terms().stream().map(t->t.values().getFirst()).toList()));
            }else require(before.toString().equals(after.toString()));
        }
        require(replaced==1);
    }
}
