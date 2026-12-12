package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.statement.upsert.*;

/** Offline source-only preview. Parentheses are boundaries in the fixed SOAR callback. */
final class FixedOrToIn {
    private final ParsedQuery query;
    private final Map<Column,QueryFacts.Ref> refs;
    private final List<Evidence> evidence=new ArrayList<>();
    private FixedOrToIn(ParsedQuery q){
        query=q;var facts=ColumnResolver.inspectSources(q);
        if(!OrToIn.flat(q) || facts.blockCount()!=1)throw outside();
        refs=facts.bindings();
        if(facts.refs().stream().anyMatch(r->r.node().getTable()!=null && r.status()!=QueryFacts.Status.SOURCE_ONLY))throw outside();
    }
    static OfflineSqlCandidate preview(String sql){
        if(sql==null||sql.length()>10000)throw outside();
        var branches=branches(sql);
        var result=new StringBuilder(sql);
        var locations=new ArrayList<Evidence>();
        int shift=0,last=0;
        for(var block:branches){
            var q=new ParsedQuery(sql,block);
            var state=new FixedOrToIn(q);
            var roots=new ArrayList<Expression>();
            for(var join:SelectGuard.list(block.getJoins())){
                for(var on:join.getOnExpressions()){
                    // c12ae96 replaces children of WHERE, parentheses, AND or OR,
                    // not a bare OR whose direct parent is a JOIN condition.
                    if(on instanceof OrExpression or){
                        roots.add(or.getLeftExpression());
                        roots.add(or.getRightExpression());
                    }else roots.add(on);
                }
            }
            if(block.getWhere()!=null)roots.add(block.getWhere());
            for(var root:roots){
                int before=state.evidence.size();
                var text=state.render(root);
                if(state.evidence.size()==before)continue;
                var span=q.extent(root);
                if(span.start()<last)throw outside();
                result.replace(span.start()+shift,span.end()+shift,text);
                last=span.end();
                shift=result.length()-sql.length();
            }
            locations.addAll(state.evidence);
        }
        if(locations.isEmpty())throw new IllegalArgumentException("同一查询块和括号层内没有可合并的同列 OR 常量比较。");
        if(branches(result.toString()).size()!=branches.size())throw outside();
        return new OfflineSqlCandidate("or2in",result.toString(),"SEMANTICS_CHANGE_PREVIEW",locations,
                List.of("仅离线预览同一查询块内的常量合并，不跨别名、ON、WHERE、括号或分支；未确认列类型、校对规则或写入效果，禁止自动执行。"));
    }
    private static List<PlainSelect> branches(String sql){
        var stmt=OfflineInput.single(sql);
        if(stmt instanceof Select select)return SelectGuard.predicateBranches(sql,select,true);
        // Check the whole write, not just the predicate, before exposing a preview.
        var tokens=SelectGuard.tokens(sql);
        if(tokens.contains("?"))throw new UnboundParameterException();
        Select source=switch(stmt){
            case Insert i when SelectGuard.list(i.getWithItemsList()).isEmpty() && i.getOutputClause()==null
                    && i.getReturningClause()==null && SelectGuard.list(i.getDuplicateUpdateSets()).isEmpty() -> i.getSelect();
            case Upsert u when u.getUpsertType()==UpsertType.REPLACE -> u.getSelect();
            default -> null;
        };
        if(source!=null){
            var span=OfflineInput.fragment(sql,source).span();
            return SelectGuard.predicateBranches(sql.substring(span.start()),source,true);
        }
        if(tokens.contains("SELECT"))throw outside();
        var target=WriteWhereRewrite.target(sql,stmt,true);
        // Adapt the existing target and predicate nodes to the resolver. No SQL
        // serialization, re-lexing of a synthetic query or offset translation.
        var block=new PlainSelect();
        block.setSelectItems(List.of());
        block.setFromItem(target.table());
        block.setWhere(target.where());
        return List.of(block);
    }
    private String render(Expression e){
        if(e instanceof ParenthesedExpressionList<?> p && p.size()==1)return "("+render(p.getFirst())+")";
        if(e instanceof AndExpression a)return render(a.getLeftExpression())+" AND "+render(a.getRightExpression());
        if(!(e instanceof OrExpression))return original(e);
        var todo=new ArrayDeque<Expression>();todo.push(e);
        var parts=new ArrayList<Part>();
        while(!todo.isEmpty()){
            var x=todo.pop();
            if(x instanceof OrExpression or){todo.push(or.getRightExpression());todo.push(or.getLeftExpression());continue;}
            if(x instanceof ParenthesedExpressionList<?> || x instanceof AndExpression){parts.add(new Part(render(x),null,null,null));continue;}
            var t=leaf(x);
            if(t==null){parts.add(new Part(original(x),null,null,null));continue;}
            String col=query.source(t.ref().node());
            // The fixed callback can look into the immediate left OR, not an
            // arbitrary ancestor. In a longer left-deep chain only its last leaf is exposed.
            int match=-1;
            for(int i=parts.size()==2?0:Math.max(0,parts.size()-1);i<parts.size();i++)
                if(col.equals(parts.get(i).column())){match=i;break;}
            if(match<0){parts.add(new Part(t.original(),col,t.family(),new LinkedHashSet<>(t.values())));continue;}
            var prior=parts.remove(match);
            if(prior.family()!=t.family())throw new IllegalArgumentException("同列 OR 分支的常量类型不一致，不合并。");
            var values=prior.values();values.addAll(t.values());
            String merged=values.size()==1?col+" = "+values.getFirst():col+" IN ("+String.join(", ",values)+")";
            parts.add(new Part(merged,col,t.family(),values));
            var span=query.extent(x);evidence.add(Evidence.sql(span,"merged_or_term",query.sql().substring(span.start(),span.end()),"sql"));
        }
        return String.join(" OR ",parts.stream().map(Part::sql).toList());
    }
    private record Part(String sql,String column,OrToIn.Family family,LinkedHashSet<String> values){}
    private String original(Expression e){
        var span=query.extent(e);
        return query.sql().substring(span.start(),span.end());
    }
    private OrToIn.Term leaf(Expression e){
        if(e instanceof EqualsTo eq && !(eq.getLeftExpression() instanceof Column))return null;
        var t=OrToIn.term(query,e,refs);
        if(t!=null && t.ref().status()!=QueryFacts.Status.SOURCE_ONLY)throw outside();
        return t;
    }
    private static IllegalArgumentException outside(){return new IllegalArgumentException("OR 合并预览只处理基础表上列来源明确的 WHERE 或 JOIN ON 条件。");}
}
