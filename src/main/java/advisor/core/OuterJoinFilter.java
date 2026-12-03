package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;

/** A row fabricated for this specific outer edge cannot survive this block's WHERE. */
final class OuterJoinFilter {
    static void inspect(ParsedQuery q,List<QueryFacts.OuterEdge> edges,Map<Column,QueryFacts.Ref> refs,List<Finding> findings){
        for(var edge:edges){
            var rejected=proof(edge.where(),edge.nullable(),refs);
            if(rejected==null)continue;
            var span=q.extent(rejected);
            findings.add(new Finding("JOI.003",Finding.Severity.INFO,"WHERE 会滤除该外连接补出的 NULL 行。",
                List.of(Evidence.sql(ParsedQuery.span(edge.join()),"outer_join",q.source(edge.join()),"sql"),
                        Evidence.sql(span,"rejecting_predicate",q.sql().substring(span.start(),span.end()),"sql")),
                "若要保留未匹配行，请核对过滤条件的位置；若不需要，核对 INNER JOIN 的意图。优化器可能已简化，不自动改写或推断提速。"));
        }
    }
    private static Expression proof(Expression e,QueryScope.Output nullable,Map<Column,QueryFacts.Ref> refs){
        if(e instanceof ParenthesedExpressionList<?> par && par.size()==1)return proof(par.getFirst(),nullable,refs);
        if(e instanceof AndExpression both){
            var left=proof(both.getLeftExpression(),nullable,refs);
            return left!=null?left:proof(both.getRightExpression(),nullable,refs);
        }
        if(e instanceof OrExpression either)return proof(either.getLeftExpression(),nullable,refs)!=null &&
                proof(either.getRightExpression(),nullable,refs)!=null?e:null;
        if(e instanceof IsNullExpression n)return n.isNot() && optional(n.getLeftExpression(),nullable,refs)?e:null;
        if(e instanceof Between b)return optional(b.getLeftExpression(),nullable,refs)?e:null;
        if(e instanceof InExpression in)return optional(in.getLeftExpression(),nullable,refs)?e:null;
        if(e instanceof BinaryExpression b && (b instanceof EqualsTo || b instanceof NotEqualsTo || b instanceof LikeExpression ||
                b instanceof MinorThan || b instanceof MinorThanEquals || b instanceof GreaterThan || b instanceof GreaterThanEquals))
            return optional(b.getLeftExpression(),nullable,refs) || optional(b.getRightExpression(),nullable,refs)?e:null;
        return null;
    }
    private static boolean optional(Expression e,QueryScope.Output nullable,Map<Column,QueryFacts.Ref> refs){
        if(!(e instanceof Column c))return false;
        var ref=refs.get(c);
        return ref!=null && ref.status()==QueryFacts.Status.BOUND && nullable.contains(ref.owner());
    }
}
