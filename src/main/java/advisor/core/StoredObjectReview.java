package advisor.core;

import java.util.List;
import java.util.Set;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;

/** Header-only offline audit. The routine body is opaque, never sent to JDBC. */
final class StoredObjectReview {
    private final CCJSqlParser lexer;
    private StoredObjectReview(String sql){lexer=CCJSqlParserUtil.newParser(sql);}
    static Finding inspect(String sql){return new StoredObjectReview(sql).declaration(sql);}
    private String peek(){return lexer.getToken(1).image;}
    private boolean take(String word){
        if(!word.equalsIgnoreCase(peek()))return false;
        lexer.getNextToken();return true;
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Unsupported stored-object declaration or statement boundary");}
    private void need(String word){if(!take(word))throw invalid();}
    private static boolean name(String word){
        return word.matches("[\\p{L}_][\\p{L}\\p{N}_$]*") || word.matches("`(?:[^`\\r\\n]|``)+`");
    }
    private Token identifier(){
        if(!name(peek()))throw invalid();
        return lexer.getNextToken();
    }
    private void accountPart(){
        String s=peek();
        if(!name(s) && !(s.length()>1 && s.startsWith("'") && s.endsWith("'")))throw invalid();
        lexer.getNextToken();
    }
    private Finding declaration(String sql){
        if(!take("CREATE"))return null;
        if(take("DEFINER")){
            need("=");
            if(take("CURRENT_USER")){if(take("("))need(")");}
            else{accountPart();if(take("@"))accountPart();}
        }
        String code;
        if(take("TRIGGER"))code="FUN.007";
        else if(take("PROCEDURE"))code="FUN.008";
        else if(take("FUNCTION"))code="FUN.009";
        else return null;
        if(sql.contains("/*!") || sql.contains("/*+"))throw invalid();
        if(take("IF")){need("NOT");need("EXISTS");}
        Token first=identifier(),last=first;
        if(take("."))last=identifier();
        // Never echo comments between the qualifiers (they could contain secrets).
        int start=first.absoluteBegin-1,end=last.absoluteEnd-1;
        String raw=sql.substring(start,end);
        if(last!=first && !sql.substring(first.absoluteEnd-1,last.absoluteBegin-1).matches("\\s*\\.\\s*"))throw invalid();
        if(code.equals("FUN.007")){
            if(!take("BEFORE"))need("AFTER");
            if(!take("INSERT") && !take("DELETE"))need("UPDATE");
            need("ON");identifier();if(take("."))identifier();
            need("FOR");need("EACH");need("ROW");
            if(peek().isEmpty() || peek().equals(";"))throw invalid();
        }else{
            need("(");int depth=1;
            while(depth>0){
                if(peek().isEmpty() || take(";"))throw invalid();
                if(take("("))depth++;else if(take(")"))depth--;else lexer.getNextToken();
            }
        }
        bodyBoundary();
        var e=Evidence.sql(new Evidence.Span(start,end),"fragment",raw,"sql");
        return new Finding(code,Finding.Severity.INFO,"检测到存储对象的创建声明。",List.of(e),
                "核对数据库内逻辑的调用、权限和部署依赖；仅识别声明，不校验或执行例程体。");
    }
    private static final Set<String> QUALIFIED_END=Set.of("IF","WHILE","LOOP","REPEAT");
    private void bodyBoundary(){
        // In the single-statement subset the first delimiter ends the input.
        while(!peek().isEmpty() && !peek().equals(";")){
            if(take("BEGIN")){
                compoundBoundary();
                break;
            }
            lexer.getNextToken();
        }
        take(";");if(!peek().isEmpty())throw invalid();
    }
    private void compoundBoundary(){
        var stack=new java.util.ArrayDeque<String>();
        stack.push("BEGIN");
        while(!stack.isEmpty()){
            if(peek().isEmpty())throw invalid();
            if(take("BEGIN"))stack.push("BEGIN");
            else if(take("CASE"))stack.push("CASE");
            else if(take("END")){
                String next=peek().toUpperCase(java.util.Locale.ROOT);
                if(QUALIFIED_END.contains(next)){lexer.getNextToken();continue;}
                if(take("CASE") && !stack.peek().equals("CASE"))throw invalid();
                stack.pop();
            }else lexer.getNextToken();
        }
    }
}
