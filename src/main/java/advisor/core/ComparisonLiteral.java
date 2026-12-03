package advisor.core;

import java.util.Set;
import net.sf.jsqlparser.expression.*;

/** Classify the lexeme, not its rounded Java double value. Never evaluates an expression. */
enum ComparisonLiteral {
    STRING, INTEGER, DECIMAL, APPROXIMATE;

    // SOAR RuleImplicitConversion's declared literal families, not MySQL cast rules.
    // The metadata-only audit can flag even an exact, valid cross-family comparison.
    private static final Set<String> TEXT_OR_TIME=Set.of("char","varchar","tinytext","text","mediumtext","longtext",
            "date","time","datetime","timestamp","year");
    private static final Set<String> INTEGRAL=Set.of("tinyint","smallint","mediumint","int","integer","bigint","timestamp","year","bit");
    private static final Set<String> FRACTIONAL=Set.of("decimal","numeric","float","double","real");
    boolean typicalFor(String type){
        return switch(this){
            case STRING -> TEXT_OR_TIME.contains(type);
            case INTEGER -> INTEGRAL.contains(type);
            case DECIMAL, APPROXIMATE -> FRACTIONAL.contains(type);
        };
    }

    // NULL contributes three-valued predicate semantics but no literal conversion family.
    static boolean listMember(Object operand){return operand instanceof NullValue || of(operand)!=null;}

    static ComparisonLiteral of(Object operand){
        if(operand instanceof StringValue)return STRING;
        if(operand instanceof SignedExpression s){
            if(s.getSign()!='-' && s.getSign()!='+')return null;
            operand=s.getExpression();
        }
        if(operand instanceof LongValue)return INTEGER;
        if(operand instanceof DoubleValue d){
            var spelling=d.toString();
            return spelling.indexOf('e')>=0 || spelling.indexOf('E')>=0?APPROXIMATE:DECIMAL;
        }
        return null;
    }
}
