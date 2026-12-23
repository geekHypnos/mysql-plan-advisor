package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.select.PlainSelect;
import static advisor.core.AutomaticShape.*;

/** Admission only. Reuse the diagnostic match and candidate, never a second rewrite. */
final class OrKeys {
    private final ParsedQuery source;
    private final MembershipJoin.Scope scope;
    private final List<EqualsTo> terms=new ArrayList<>();
    private final Map<String,List<String>> groups=new LinkedHashMap<>();

    OrKeys(ParsedQuery query){
        source=query;
        var p=query.ast();
        check(p);
        scope=new MembershipJoin.Scope((Table)p.getFromItem());
        for(var item:p.getSelectItems()){
            require(item.getAlias()==null && item.getExpression() instanceof Column);
            scope.reference((Column)item.getExpression());
        }
        for(var e:branches(p.getWhere())){
            if(!(e instanceof EqualsTo eq && eq.getLeftExpression() instanceof Column col))
                throw new Invalid(Issue.OR_SCOPE_LIMIT);
            scope.reference(col);
            var value=eq.getRightExpression();
            require(ConstantFilter.integer(value).isPresent());
            terms.add(eq);
            String key=col.getColumnName().toLowerCase(Locale.ROOT);
            groups.computeIfAbsent(key,k->new ArrayList<>()).add(value.toString());
        }
        require(groups.size()<=2 && terms.size()>groups.size());
    }
    private static void require(boolean ok){if(!ok)throw new Invalid(Issue.OR_SCOPE_LIMIT);}
    private static void check(PlainSelect p){
        require(p.getFromItem() instanceof Table t && t.getAlias()==null && t.getSchemaName()==null &&
                SelectGuard.list(p.getJoins()).isEmpty() && p.getSelectItems().size()<=8 &&
                p.getDistinct()==null && p.getWhere()!=null && p.getLimit()==null && p.getOffset()==null &&
                p.getOrderByElements()==null && p.getGroupBy()==null && p.getHaving()==null);
    }
    private static List<Expression> branches(Expression where){
        var pending=new ArrayDeque<Expression>();
        var result=new ArrayList<Expression>();
        pending.push(where);
        while(!pending.isEmpty()){
            var e=pending.pop();
            if(e instanceof ParenthesedExpressionList<?> l && l.size()==1)pending.push(l.getFirst());
            else if(e instanceof OrExpression or){
                pending.push(or.getRightExpression());
                pending.push(or.getLeftExpression());
            }else result.add(e);
            require(result.size()+pending.size()<=16);
        }
        return result;
    }
    Map<String,Set<String>> refs(){return Map.of(scope.table().getName(),scope.required());}
    Issue prove(CreateTable table){
        for(var eq:terms)
            if(!TableUniqueness.fits(table,((Column)eq.getLeftExpression()).getColumnName(),eq.getRightExpression()))
                return Issue.FILTER_DOMAIN_UNPROVEN;
        return null;
    }
    OptimizationCandidates build(SqlRules.Matches matches,List<RewriteCandidate> candidates){
        require(matches.orToIn().size()==1 && matches.ranges().isEmpty());
        var m=matches.orToIn().getFirst();
        require(m.terms().size()==terms.size() && m.predicate().span().equals(source.extent(source.ast().getWhere())));
        for(int i=0;i<terms.size();i++){
            var ref=m.terms().get(i).ref();
            require(ref.status()==QueryFacts.Status.BOUND && ref.node()==terms.get(i).getLeftExpression()
                    && ref.owner().table().equals(scope.table().getName()));
        }
        var eligible=candidates.stream().filter(c->c.ruleCode().equals("OR_EQ_TO_IN") &&
                c.sourceSpan().equals(m.predicate().span())).toList();
        require(eligible.size()==1);
        var c=eligible.getFirst();
        verify(c.candidateSql());
        var edit=new OptimizationCandidates.Edit(c.ruleCode(),c.blockId(),m.predicate().span());
        return new OptimizationCandidates(List.of(new OptimizationCandidates.Choice("C1",c.candidateSql(),
                List.of(edit),c.preconditions())),List.of());
    }
    void verify(String sql){
        var q=SelectGuard.parseForAnalysis(sql).ast();
        check(q);
        require(q.getFromItem().toString().equals(scope.table().toString()) &&
                q.getSelectItems().toString().equals(source.ast().getSelectItems().toString()));
        var out=branches(q.getWhere());
        require(out.size()==groups.size());
        int i=0;
        for(var group:groups.entrySet()){
            var e=out.get(i++);
            var values=group.getValue();
            var first=terms.stream().map(t->(Column)t.getLeftExpression())
                    .filter(c->c.getColumnName().equalsIgnoreCase(group.getKey())).findFirst().orElseThrow();
            if(values.size()==1){
                require(e instanceof EqualsTo eq && first.toString().equals(eq.getLeftExpression().toString()) &&
                        values.getFirst().equals(eq.getRightExpression().toString()));
            }else require(e instanceof InExpression in && !in.isNot() &&
                    first.toString().equals(in.getLeftExpression().toString()) &&
                    in.getRightExpression() instanceof ParenthesedExpressionList<?> list &&
                    values.equals(list.stream().map(Object::toString).toList()));
        }
    }
}
