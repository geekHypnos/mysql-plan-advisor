package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;

/** Advisory-only interpretation of SOAR's literal bytes, never a SQL truth or rewrite proof. */
final class FixedPredicateCallback {
    private boolean reportedTrue,reportedFalse;
    private final Set<Expression> visited=Collections.newSetFromMap(new IdentityHashMap<>());
    void inspect(String sql,Object object,boolean root,List<Finding> out){
        if(reportedTrue && reportedFalse)return;
        if(object instanceof net.sf.jsqlparser.statement.select.SelectItem<?> item)object=item.getExpression();
        if(!(object instanceof Expression e))return;
        if(!root && !visited.add(e))return;
        Boolean positive=null;
        if(root&&value(sql,e)!=null)positive=true;
        else if(e instanceof BinaryExpression b && Set.of("=","<=>","<>","!=").contains(b.getStringExpression())){
            String l=value(sql,b.getLeftExpression()),r=value(sql,b.getRightExpression());
            if(l!=null&&r!=null)positive=l.equals(r)==Set.of("=","<=>").contains(b.getStringExpression());
        }
        else if(e instanceof Between b && !b.isNot() &&
                atoi(value(sql,b.getBetweenExpressionStart()))>atoi(value(sql,b.getBetweenExpressionEnd())))positive=false;
        if(positive==null){
            if(e instanceof BinaryExpression b){
                inspect(sql,b.getLeftExpression(),false,out);inspect(sql,b.getRightExpression(),false,out);
            }else if(e instanceof ParenthesedExpressionList<?> p)for(var part:p)inspect(sql,part,false,out);
            else if(e instanceof NotExpression n)inspect(sql,n.getExpression(),false,out);
            return;
        }
        if(positive?reportedTrue:reportedFalse)return;
        if(positive)reportedTrue=true;else reportedFalse=true;
        var span=e instanceof Between b && e.getASTNode()==null
                ?new Evidence.Span(OfflineInput.fragment(sql,b.getLeftExpression()).span().start(),
                                   OfflineInput.fragment(sql,b.getBetweenExpressionEnd()).span().end())
                :OfflineInput.fragment(sql,e).span();
        out.add(new Finding(positive?"RES.007":"RES.006",Finding.Severity.INFO,"固定版 SOAR 字面量规则命中。",
                List.of(Evidence.sql(span,"fixed_literal_callback",true,"sql")),
                "这是固定版的字面量匹配，不等于 MySQL 的真假判定；不会据此删除谓词。"));
    }
    // strconv.Atoi returns zero on syntax errors and saturates on overflow.
    private static long atoi(String s){
        if(s==null || !s.matches("[+-]?[0-9]+"))return 0;
        try{return Long.parseLong(s);}catch(NumberFormatException overflow){return s.startsWith("-")?Long.MIN_VALUE:Long.MAX_VALUE;}
    }
    // Parse-only compatibility: the fixed parser folds a sequence of unary +/- on
    // an integer; JSqlParser accepts one sign. Keep offsets and never return this SQL.
    static net.sf.jsqlparser.statement.Statement parseForReview(String sql,
            java.util.function.Function<String,net.sf.jsqlparser.statement.Statement> parse){
        if(sql.contains("``") && !sql.contains("/*!") && !sql.contains("/*+"))
            try{sql=joinedIdentifiers(sql);}
            catch(net.sf.jsqlparser.parser.TokenMgrException ignored){/* Preserve the ordinary parser failure. */}
        try{return parse.apply(sql);}
        catch(IllegalArgumentException original){
            if(!(original.getCause() instanceof net.sf.jsqlparser.JSQLParserException)
                    || sql.contains("/*!") || sql.contains("/*+"))throw original;
            var lexer=net.sf.jsqlparser.parser.CCJSqlParserUtil.newParser(sql);
            var text=new StringBuilder(sql);boolean changed=false;
            for(var t=lexer.getNextToken();t.kind!=0;t=lexer.getNextToken()){
                if(!Set.of("LIKE","LIMIT","OFFSET").contains(t.image.toUpperCase(Locale.ROOT)))continue;
                var signs=new ArrayList<Integer>();int minus=0;
                while(Set.of("+","-").contains(lexer.getToken(1).image)){
                    var sign=lexer.getNextToken();int at=sign.absoluteBegin-1;
                    signs.add(at);if("-".equals(sign.image))minus++;
                }
                if(signs.size()<2 || !lexer.getToken(1).image.matches("[0-9]+"))continue;
                text.setCharAt(signs.getFirst(),minus%2==0?'+':'-');
                for(int i=1;i<signs.size();i++)text.setCharAt(signs.get(i),' ');
                changed=true;
            }
            if(!changed)throw original;
            return parse.apply(text.toString());
        }
    }
    // JSqlParser splits a doubled backtick into adjacent quoted names. Use a
    // collision-free, equal-width marker for this advisory AST only. Evidence
    // still indexes the original SQL. Never normalize quoted data or comments.
    private static String joinedIdentifiers(String sql){
        if(sql.indexOf('\ue000')>=0)return sql;
        var lexer=net.sf.jsqlparser.parser.CCJSqlParserUtil.newParser(sql);
        var text=new StringBuilder(sql);
        int previous=-1;
        for(var t=lexer.getNextToken();t.kind!=0;t=lexer.getNextToken()){
            if(!t.image.startsWith("`") || !t.image.endsWith("`"))continue;
            int at=t.absoluteBegin-1;
            if(previous==at)text.replace(at-1,at+1,"\ue000\ue000");
            previous=t.absoluteEnd-1;
        }
        return text.toString();
    }
    static String likeCode(String sql,LikeExpression like){
        if(like.isNot() || like.getLikeKeyWord()!=LikeExpression.KeyWord.LIKE)return null;
        var rhs=like.getRightExpression();
        // Vitess folds unary +/- only on integer SQLVal operands. A bind name is
        // not pattern text, even if its identifier ends in an underscore.
        if(rhs instanceof SignedExpression){
            while(rhs instanceof SignedExpression s && (s.getSign()=='+' || s.getSign()=='-'))rhs=s.getExpression();
            return rhs instanceof LongValue?"ARG.002":null;
        }
        if(rhs instanceof JdbcNamedParameter || rhs instanceof JdbcParameter || rhs instanceof LongValue ||
                rhs instanceof DoubleValue || rhs instanceof HexValue)
            return "ARG.002";
        var literal=value(sql,rhs);
        if(literal==null || literal.isEmpty())return null;
        if(wildcard(literal.charAt(0)))return "ARG.001";
        return wildcard(literal.charAt(literal.length()-1))?null:"ARG.002";
    }
    private static boolean wildcard(char c){return c=='%' || c=='_';}
    static String value(String sql,Expression e){
        if(e instanceof JdbcNamedParameter p)return ":"+p.getName();
        if(e instanceof JdbcParameter p && p.getIndex()!=null)return ":v"+p.getIndex();
        if(e instanceof HexValue hex){
            String raw=hex.getValue();
            if(raw.length()>2 && raw.charAt(1)==39 && raw.endsWith("'"))return raw.substring(2,raw.length()-1);
            return raw;
        }
        boolean quoted=e instanceof StringValue || (e instanceof net.sf.jsqlparser.schema.Column c
                && c.getTable()==null && c.getColumnName().startsWith("\""));
        if(e instanceof LongValue||e instanceof DoubleValue||quoted||e instanceof SignedExpression){
            if(e instanceof SignedExpression s&&!(s.getExpression() instanceof LongValue))return null;
            Evidence.Span span;
            try{span=OfflineInput.fragment(sql,e).span();}catch(IllegalArgumentException missing){return null;}
            String raw=sql.substring(span.start(),span.end());
            if(quoted){
                if(e instanceof StringValue v && "B".equalsIgnoreCase(v.getPrefix()) &&
                        raw.length()>2 && (raw.charAt(0)=='b' || raw.charAt(0)=='B'))return FixedVitessWords.stringValue(raw.substring(1));
                return FixedVitessWords.stringValue(raw);
            }
            if(e instanceof SignedExpression signed){
                var last=e.getASTNode().jjtGetLastToken();
                return (signed.getSign()=='-'?"-":"")+last.image;
            }
            return raw;
        }
        return null;
    }
}
