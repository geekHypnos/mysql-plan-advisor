package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** Shared AST shapes only: the online advisor must still check bound types and metadata. */
record IndexPredicate(Column column,boolean equality,List<?> values,Column peer) {
    record Membership(Column outer,Column inner){}
    static Membership membership(QueryFacts.Predicate p){
        if(p.origin()==QueryFacts.Origin.WHERE && p.conjunctive() && p.expression() instanceof InExpression in && !in.isNot() &&
                in.getLeftExpression() instanceof Column left &&
                in.getRightExpression() instanceof ParenthesedSelect sub &&
                sub.getSelect() instanceof PlainSelect inner && inner.getSelectItems().size()==1 &&
                inner.getSelectItem(0).getExpression() instanceof Column right)return new Membership(left,right);
        return null;
    }
    static List<IndexPredicate> offlineParts(Expression e,boolean fixedNoEnv){
        // IndexAdvise counts tuple elements (including NULL), not distinct usable
        // lookups. Its first syntactic range consumes the no-environment range slot.
        if(fixedNoEnv && e instanceof InExpression in && !in.isNot() && in.getLeftExpression() instanceof Column c &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> list && !list.isEmpty() &&
                list.stream().anyMatch(NullValue.class::isInstance) && list.stream().allMatch(v->v instanceof NullValue || literal(v)))
            return List.of(new IndexPredicate(c,list.size()==1,list,null));
        if(fixedNoEnv && e instanceof Between b && b.getLeftExpression() instanceof Column c &&
                descending(b.getBetweenExpressionStart(),b.getBetweenExpressionEnd()))
            return List.of(new IndexPredicate(c,false,List.of(b.getBetweenExpressionStart(),b.getBetweenExpressionEnd()),null));
        // Pinned SOAR treats patterns other than leading % as hints, not proven ranges.
        if(e instanceof LikeExpression l && l.getLeftExpression() instanceof Column c &&
                l.getRightExpression() instanceof StringValue pattern &&
                (l.getEscape()==null ? !pattern.getValue().startsWith("%") : LikePrefix.of(l)==LikePrefix.FIXED))
            return List.of(new IndexPredicate(c,false,List.of(pattern),null));
        return parts(e);
    }
    static List<IndexPredicate> parts(Expression e){
        if(e instanceof InExpression in && !in.isNot() && in.getLeftExpression() instanceof Column c &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> list){
            // Only positive IN in a filter / join condition: NULL may produce
            // UNKNOWN but cannot introduce a matching key. Never rewrite the SQL.
            var lookups=list.stream().filter(v->!(v instanceof NullValue)).toList();
            if(!lookups.isEmpty() && lookups.stream().allMatch(IndexPredicate::literal))
                return List.of(new IndexPredicate(c,lookups.size()==1,lookups,null));
        }
        if(e instanceof Between b && b.getLeftExpression() instanceof Column c){
            var lo=b.getBetweenExpressionStart();var hi=b.getBetweenExpressionEnd();
            if(literal(lo) && literal(hi) && !descending(lo,hi))
                return List.of(new IndexPredicate(c,false,List.of(lo,hi),null));
        }
        // Truth tests can match multiple distinct values, including NULL for IS NOT.
        if(e instanceof IsBooleanExpression b && b.getLeftExpression() instanceof Column c)
            return List.of(new IndexPredicate(c,false,List.of(),null));
        if(e instanceof IsNullExpression n && n.getLeftExpression() instanceof Column c)
            return List.of(new IndexPredicate(c,!n.isNot(),List.of(),null));
        if(e instanceof LikeExpression l && !l.isNot() && l.getLeftExpression() instanceof Column c && LikePrefix.of(l)==LikePrefix.FIXED)
            return List.of(new IndexPredicate(c,false,List.of(l.getRightExpression()),null));
        if(e instanceof CosineSimilarity eq){
            var l=eq.getLeftExpression();var r=eq.getRightExpression();
            if(l instanceof Column col && r instanceof NullValue)return List.of(new IndexPredicate(col,true,List.of(),null));
            if(r instanceof Column col && l instanceof NullValue)return List.of(new IndexPredicate(col,true,List.of(),null));
            var parts=new ArrayList<IndexPredicate>(2);side(parts,l,r,true);side(parts,r,l,true);return parts;
        }
        if(e instanceof EqualsTo || e instanceof GreaterThan || e instanceof GreaterThanEquals || e instanceof MinorThan ||
                e instanceof MinorThanEquals || e instanceof NotEqualsTo){
            var b=(BinaryExpression)e;var parts=new ArrayList<IndexPredicate>(2);
            side(parts,b.getLeftExpression(),b.getRightExpression(),e instanceof EqualsTo);
            side(parts,b.getRightExpression(),b.getLeftExpression(),e instanceof EqualsTo);
            return parts;
        }
        return List.of();
    }
    private static void side(List<IndexPredicate> parts,Expression lhs,Expression rhs,boolean eq){
        if(lhs instanceof Column c){
            if(rhs instanceof Column peer)parts.add(new IndexPredicate(c,eq,List.of(),peer));
            else if(literal(rhs))parts.add(new IndexPredicate(c,eq,List.of(rhs),null));
        }
    }
    private static boolean descending(Expression a,Expression b){
        var l=ComparisonLiteral.of(a);var r=ComparisonLiteral.of(b);
        if(!(l==ComparisonLiteral.INTEGER || l==ComparisonLiteral.DECIMAL) ||
                !(r==ComparisonLiteral.INTEGER || r==ComparisonLiteral.DECIMAL))return false;
        // Do not compare scientific literals as exact decimal: MySQL treats those as approximate.
        try{return new java.math.BigDecimal(a.toString()).compareTo(new java.math.BigDecimal(b.toString()))>0;}
        catch(NumberFormatException ignored){return false;}
    }
    private static boolean literal(Object v){return v instanceof JdbcParameter || ComparisonLiteral.of(v)!=null;}
}
