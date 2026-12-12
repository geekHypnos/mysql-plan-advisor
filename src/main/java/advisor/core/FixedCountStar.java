package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.TablesNamesFinder;

/** Textual compatibility only. Unlike CountStar, never authorizes even an EXPLAIN. */
final class FixedCountStar extends TablesNamesFinder<Void> {
    private final String sql;
    private final NavigableMap<Integer,Evidence> edits=new TreeMap<>();
    private FixedCountStar(String sql){this.sql=sql;}
    static OfflineSqlCandidate preview(String sql){
        if(sql==null || sql.length()>10000 || !(OfflineInput.single(sql) instanceof Select s))throw unsupported();
        var lexer=CCJSqlParserUtil.newParser(sql);int end=0;
        for(var t=lexer.getNextToken();t.kind!=0;t=lexer.getNextToken()){
            if("?".equals(t.image))throw new UnboundParameterException();
            if(!sql.substring(end,t.absoluteBegin-1).isBlank())throw unsupported();
            end=t.absoluteEnd-1;
        }
        if(!sql.substring(end).isBlank())throw unsupported();
        var scan=new FixedCountStar(sql);scan.getTables((Statement)s);
        if(scan.edits.isEmpty())throw unsupported();
        var out=new StringBuilder(sql);
        for(var e:scan.edits.descendingMap().values())out.replace(e.span().start(),e.span().end(),"*");
        return new OfflineSqlCandidate("countstar",out.toString(),"SEMANTICS_CHANGE_PREVIEW",List.copyOf(scan.edits.values()),
                List.of("仅复现固定版文本。NULL、DISTINCT、列标签可能改变结果；限定星号或聚合分组序号可能不是有效 MySQL。不可执行或用于验证。"));
    }
    @Override public <S> Void visit(Function f,S ctx){
        if(f.getMultipartName().size()==1 && "count".equalsIgnoreCase(f.getName()) && f.getParameters()!=null &&
                !f.getParameters().isEmpty() && f.getParameters().getFirst() instanceof Column c){
            var t=c.getASTNode()==null?null:c.getASTNode().jjtGetLastToken();
            if(t==null || !t.image.equals(c.getColumnName()) || !t.image.matches("[A-Za-z_][A-Za-z_0-9]*|`(?:[^`]|``)+`"))throw unsupported();
            var span=new Evidence.Span(t.absoluteBegin-1,t.absoluteEnd-1);
            if(!sql.substring(span.start(),span.end()).equals(t.image))throw unsupported();
            edits.put(span.start(),Evidence.sql(span,"fixed_count_argument",t.image,"sql"));
        }
        return super.visit(f,ctx);
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("固定版 COUNT 预览需要直接列参数，不推断表达式或带注释的文本。");}
}
