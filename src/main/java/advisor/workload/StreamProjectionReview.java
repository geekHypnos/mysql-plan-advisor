package advisor.workload;

import advisor.core.*;
import java.util.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;

/** A Vitess STREAM projection is not an executable MySQL SELECT. Inspect only a direct column or star. */
final class StreamProjectionReview {
    private static boolean identifier(Token t){
        return t.image.matches("[A-Za-z_$][A-Za-z0-9_$]*|`(?:[^`\\r\\n]|``)++`");
    }
    static List<Finding> review(String sql){
        var p=CCJSqlParserUtil.newParser(sql);
        if(!p.getNextToken().image.equalsIgnoreCase("STREAM") || sql.contains("/*!") || sql.contains("/*+"))
            throw new IllegalArgumentException("Unsupported STREAM");
        var projection=p.getNextToken();
        if(identifier(projection) && ".".equals(p.getToken(1).image)){p.getNextToken();projection=p.getNextToken();}
        if(!identifier(projection) && !"*".equals(projection.image))throw new IllegalArgumentException("Unsupported projection");
        if(!p.getNextToken().image.equalsIgnoreCase("FROM") || !identifier(p.getNextToken()))throw new IllegalArgumentException("Expected source");
        if(".".equals(p.getToken(1).image)){p.getNextToken();if(!identifier(p.getNextToken()))throw new IllegalArgumentException("Expected source");}
        if(";".equals(p.getToken(1).image))p.getNextToken();
        if(p.getNextToken().kind!=0)throw new IllegalArgumentException("Expected end");
        if(!"*".equals(projection.image))return List.of();
        var span=new Evidence.Span(projection.absoluteBegin-1,projection.absoluteEnd-1);
        return List.of(new Finding("COL.001",Finding.Severity.INFO,"流查询使用通配符。",List.of(Evidence.sql(span,"fragment","*","sql")),
                "显式列出流消费者需要的字段，以免表结构变化改变投影。"));
    }
}
