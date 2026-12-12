package advisor.core;

import java.util.regex.Pattern;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.alter.Alter;
import net.sf.jsqlparser.statement.alter.AlterExpression;
import net.sf.jsqlparser.statement.alter.AlterOperation;

/** MySQL ALTER forms missing from the offline parser. Never used for executable SQL. */
final class AlterReviewSyntax {
    private static final String ID="(?:[a-z_][a-z_0-9$]*|`(?:[^`]|``)+`)";
    private static final String NAME="(?:[a-z_][a-z_0-9]*|'[a-z_][a-z_0-9]*')";
    private static final String VALUE="\\s*(?:=\\s*)?"+NAME;
    private static final String COLLATE="COLLATE\\b"+VALUE;
    private static final Pattern HEADER=Pattern.compile("(?i)\\s*ALTER\\s+TABLE\\s+"+ID+"(?:\\s*\\.\\s*"+ID+")?\\s+");
    private static final Pattern CHARSET_ALIAS=Pattern.compile("(?i)(?:DEFAULT\\s+)?CHARSET\\b\\s*(?:=\\s*)?("+NAME+")"+
            "(?:\\s+COLLATE\\b\\s*(?:=\\s*)?("+NAME+"))?");
    private static final Pattern CHARSET_OPTION=Pattern.compile("(?i)(?:(?:DEFAULT\\s+|CONVERT\\s+TO\\s+)?CHARACTER\\s+SET\\b"
            +VALUE+"(?:\\s+"+COLLATE+")?|(?:DEFAULT\\s+)?"+COLLATE+")");
    private static final Pattern FOREIGN=Pattern.compile("(?i)DROP\\s+(FOREIGN)\\s+KEY\\s+"+ID);
    static java.util.regex.Matcher charsetOptions(AlterExpression e){
        if(e.getOperation()!=AlterOperation.UNSPECIFIC || e.getOptionalSpecifier()==null)return null;
        var m=CHARSET_ALIAS.matcher(e.getOptionalSpecifier());
        return m.matches()?m:null;
    }

    static Token afterClause(Token start){
        int depth=0;
        for(Token t=start;t!=null && t.kind!=0;t=t.next){
            if(depth==0 && ",".equals(t.image))return t.next;
            if("(".equals(t.image))depth++;else if(")".equals(t.image))depth--;
        }
        return null;
    }
    // Only locate the value already proven by the ALTER AST, inside its own clause.
    static Evidence optionValue(String sql,Token start,String kind,String value){
        for(Token t=start;t!=null && t.kind!=0 && !",".equals(t.image);t=t.next){
            if(kind.equals("COLLATE")?!t.image.equalsIgnoreCase("COLLATE"):
                    !(t.image.equalsIgnoreCase("CHARSET")||t.image.equalsIgnoreCase("SET")))continue;
            Token v=t.next;if(v!=null && "=".equals(v.image))v=v.next;
            if(v==null || !v.image.replace("'","").equalsIgnoreCase(value.replace("'","")))continue;
            int from=v.absoluteBegin-1,to=v.absoluteEnd-1;
            return Evidence.sql(new Evidence.Span(from,to),"fragment",sql.substring(from,to),"sql");
        }
        return null;
    }

    /** Reparse only after a native parser error; retain the original UTF-16 offsets. */
    static Alter parseCompatible(String sql,IllegalArgumentException original){
        var header=HEADER.matcher(sql);
        if(!header.lookingAt())throw original;
        var out=new StringBuilder(sql);
        int start=header.end(), depth=0;
        var parser=CCJSqlParserUtil.newParser(sql);
        for(var t=parser.getNextToken();;t=parser.getNextToken()){
            int pos=t.kind==0?sql.length():t.absoluteBegin-1;
            if(pos<start)continue;
            if(t.kind==0 || ";".equals(t.image) || (depth==0 && ",".equals(t.image))){
                normalizeClause(sql,out,start,pos);
                if(t.kind==0 || ";".equals(t.image))break;
                start=t.absoluteEnd-1;
            }else if("(".equals(t.image))depth++;
            else if(")".equals(t.image) && --depth<0)throw original;
        }
        if(depth!=0 || sql.contentEquals(out) || !(OfflineInput.single(out.toString()) instanceof Alter a))throw original;
        return a;
    }

    private static void normalizeClause(String sql,StringBuilder out,int start,int end){
        while(start<end && Character.isWhitespace(sql.charAt(start)))start++;
        String clause=sql.substring(start,end).stripTrailing();
        var fk=FOREIGN.matcher(clause);
        if(fk.matches()){
            // DROP KEY has the same offline finding (ALT.004), never synthesize this as a candidate.
            out.replace(start+fk.start(1),start+fk.end(1),"       ");
        }else if(CHARSET_OPTION.matcher(clause).matches()){
            for(int i=0;i<clause.length();i++)if(clause.charAt(i)=='\'')out.setCharAt(start+i,' ');
        }
    }
}
