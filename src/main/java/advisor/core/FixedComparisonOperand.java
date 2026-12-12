package advisor.core;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.SelectItem;

/** The fixed Vitess callback checks operand shape, not indexability or column ownership. */
final class FixedComparisonOperand {
    private final Set<Expression> seen=Collections.newSetFromMap(new IdentityHashMap<>());
    Expression inspect(Object value){
        if(value instanceof SelectItem<?> item)value=item.getExpression();
        if(!(value instanceof Expression e) || !seen.add(e))return null;
        if(e instanceof Between b){
            for(var part:new Expression[]{b.getLeftExpression(),b.getBetweenExpressionStart(),b.getBetweenExpressionEnd()})
                if(complex(part))return part;
        }
        if(e instanceof InExpression in && complex(in.getLeftExpression()))return in.getLeftExpression();
        if(e instanceof BinaryExpression b){
            if((b instanceof ComparisonOperator || b instanceof LikeExpression || "<=>".equals(b.getStringExpression()))
                    && complex(b.getLeftExpression()))return b.getLeftExpression();
            // Between has no JJTree node in some compound expressions.
            var left=inspect(b.getLeftExpression());
            return left!=null?left:inspect(b.getRightExpression());
        }
        if(e instanceof NotExpression n)return inspect(n.getExpression());
        if(e instanceof ParenthesedExpressionList<?> p)for(var part:p){
            var match=inspect(part);if(match!=null)return match;
        }
        return null;
    }
    private static boolean complex(Expression e){
        if(e instanceof SignedExpression s)return !(s.getExpression() instanceof LongValue);
        if(e instanceof CastExpression c && c.isImplicitCast())return false;
        return !(e instanceof Column || e instanceof LongValue || e instanceof DoubleValue || e instanceof StringValue ||
                e instanceof HexValue || e instanceof JdbcParameter || e instanceof JdbcNamedParameter || e instanceof UserVariable);
    }
}
