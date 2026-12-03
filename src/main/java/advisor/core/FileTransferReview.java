package advisor.core;

import java.util.List;
import java.util.regex.Pattern;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.select.Select;

/** Offline MySQL file clauses absent from the SQL parser. No filesystem or JDBC access. */
final class FileTransferReview {
    record Into(Select query, Finding file) {}
    private static final Pattern INTO=Pattern.compile("(?i)\\bINTO\\b"), LOAD=Pattern.compile("(?i)\\bLOAD\\b");
    private final String sql;
    private final CCJSqlParser p;
    private FileTransferReview(String sql){this.sql=sql;p=CCJSqlParserUtil.newParser(sql);}
    static Finding load(String sql){
        if(!LOAD.matcher(sql).find())return null;
        var c=new FileTransferReview(sql);
        if(!c.take("LOAD") || !c.take("DATA"))return null;
        return c.loadData();
    }
    static Into select(String sql){
        if(sql==null || !INTO.matcher(sql).find())return null;
        var c=new FileTransferReview(sql);
        if(!c.at("SELECT") && !c.at("WITH") && !c.at("("))return null;
        return c.selectInto();
    }

    private Token peek(){return p.getToken(1);}
    private boolean at(String word){return peek().image.equalsIgnoreCase(word);}
    private boolean take(String word){if(!at(word))return false;p.getNextToken();return true;}
    private Token need(String word){if(!at(word))throw unsupported();return p.getNextToken();}
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("Unsupported offline MySQL file or INTO clause");}
    private void plainText(){
        if(sql.contains("/*!") || sql.contains("/*+"))throw unsupported();
    }
    private void id(){
        String s=peek().image;
        if(!s.matches("[\\p{L}_][\\p{L}\\p{N}_$]*") && !s.matches("`(?:[^`\\r\\n]|``)+`"))throw unsupported();
        p.getNextToken();
    }
    private void literal(){
        String s=peek().image;
        if(s.length()<2 || !s.startsWith("'") || !s.endsWith("'"))throw unsupported();
        p.getNextToken();
    }
    private void list(boolean variables){
        need("(");do{if(variables)take("@");id();}while(take(","));need(")");
    }
    private void finish(){take(";");if(peek().kind!=0)throw unsupported();}

    private Finding loadData(){
        plainText();
        if(!take("LOW_PRIORITY"))take("CONCURRENT");
        boolean local=take("LOCAL");Token marker=need("INFILE");literal();
        if(!take("REPLACE"))take("IGNORE");
        need("INTO");need("TABLE");id();if(take("."))id();
        if(take("PARTITION"))list(false);
        format();
        if(take("IGNORE")){
            if(!peek().image.matches("[0-9]+"))throw unsupported();
            p.getNextToken();if(!take("ROWS"))need("LINES");
        }
        if(at("("))list(true);
        if(take("SET"))assignments();
        finish();
        return finding(marker,local?"LOAD DATA LOCAL 请求读取客户端文件。":"LOAD DATA 请求读取服务端文件。");
    }
    private void assignments(){
        do{
            id();need("=");int start=peek().absoluteBegin-1, end=start,depth=0;
            while(peek().kind!=0 && !at(";") && !(depth==0 && at(","))){
                if(at("("))depth++;
                if(at(")"))depth--;
                if(depth<0)throw unsupported();
                end=p.getNextToken().absoluteEnd-1;
            }
            if(end<=start || depth!=0)throw unsupported();
            try{CCJSqlParserUtil.parseExpression(sql.substring(start,end),false);}
            catch(JSQLParserException ex){throw unsupported();}
        }while(take(","));
    }

    private void format(){
        if(take("CHARACTER")){need("SET");id();}
        if(take("FIELDS") || take("COLUMNS")){
            if(take("TERMINATED"))byLiteral();
            if(take("OPTIONALLY")){need("ENCLOSED");byLiteral();}
            else if(take("ENCLOSED"))byLiteral();
            if(take("ESCAPED"))byLiteral();
        }
        if(take("LINES")){
            if(take("STARTING"))byLiteral();
            if(take("TERMINATED"))byLiteral();
        }
    }
    private void byLiteral(){need("BY");literal();}
    private boolean destination(){
        String next=p.getToken(2).image;
        return at("INTO") && (next.equalsIgnoreCase("OUTFILE") || next.equalsIgnoreCase("DUMPFILE") || next.equals("@"));
    }
    private Into selectInto(){
        int depth=0;
        boolean otherInto=false;
        while(peek().kind!=0 && !at(";")){
            if(destination())break;
            otherInto|=at("INTO");
            if(at("("))depth++;else if(at(")"))depth--;
            p.getNextToken();
        }
        if(!destination())return null;
        if(depth!=0 || otherInto)throw unsupported();
        plainText();
        int start=need("INTO").absoluteBegin-1;
        Finding file=null;
        if(at("@")){
            do{need("@");id();}while(take(","));
        }else{
            Token key=p.getNextToken();literal();
            if(key.image.equalsIgnoreCase("OUTFILE"))format();
            file=finding(key,"SELECT 请求将查询结果写入服务端文件。");
        }
        boolean terminal=peek().kind==0 || at(";");
        if(!terminal && !at("FROM") && !at("FOR") && !at("LOCK"))throw unsupported();
        int end=peek().kind==0?sql.length():peek().absoluteBegin-1;
        while(peek().kind!=0 && !at(";")){
            if(at("INTO") || depth==0 && (at("UNION") || at("EXCEPT") || at("INTERSECT")))throw unsupported();
            if(at("("))depth++;else if(at(")"))depth--;
            p.getNextToken();
        }
        finish();
        // Only the remaining query is parsed. Padding preserves UTF-16 spans for variable targets.
        String query=sql.substring(0,start)+" ".repeat(end-start)+sql.substring(end);
        if(!(OfflineInput.single(query) instanceof Select select))throw unsupported();
        return new Into(select,file);
    }
    private Finding finding(Token keyword,String message){
        return new Finding("RES.008",Finding.Severity.WARNING,message,
                List.of(Evidence.sql(new Evidence.Span(keyword.absoluteBegin-1,keyword.absoluteEnd-1),"fragment",keyword.image,"sql")),
                "核对传输权限、数据范围和批处理影响；此离线审查不读写文件，不执行语句。");
    }
}
