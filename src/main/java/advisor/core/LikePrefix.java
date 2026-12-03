package advisor.core;

import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;

/** Interpret only the first pattern character; do not turn LIKE into an equality. */
enum LikePrefix {
    FIXED, WILDCARD, UNKNOWN;
    static LikePrefix of(LikeExpression like){
        if(!(like.getRightExpression() instanceof StringValue literal) || literal.getValue().isEmpty())return UNKNOWN;
        String pattern=literal.getValue();
        int first=pattern.codePointAt(0);
        if(like.getEscape()!=null){
            if(!(like.getEscape() instanceof StringValue esc))return UNKNOWN;
            String s=esc.getValue();
            if(s.codePointCount(0,s.length())!=1)return UNKNOWN;
            if(first==s.codePointAt(0))return pattern.length()>Character.charCount(first)?FIXED:UNKNOWN;
        }
        return first=='%' || first=='_'?WILDCARD:FIXED;
    }
}
