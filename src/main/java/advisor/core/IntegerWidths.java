package advisor.core;

import java.util.*;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** Legacy display-width compatibility, not an integer range or storage optimization. */
final class IntegerWidths {
    private record Edit(Evidence evidence,String text){}
    static OfflineSqlCandidate normalize(String sql,boolean legacyWidthRequested){
        if(!legacyWidthRequested)throw new IllegalArgumentException("需确认目标版本接受整数显示宽度，且业务需要旧格式。");
        var edits=edits(sql);
        if(edits.isEmpty())throw new IllegalArgumentException("没有可规范化的整数显示宽度。");
        var out=new StringBuilder(sql);
        for(var e:edits.reversed()){
            var span=e.evidence.span();
            out.replace(span.start(),span.end(),e.text);
        }
        String candidate=out.toString();
        if(!edits(candidate).isEmpty())throw unsupported();
        return new OfflineSqlCandidate("intwidth",candidate,"PENDING_VALIDATION",edits.stream().map(Edit::evidence).toList(),
                List.of("目标服务器和客户端接受旧式显示宽度；不改变整数范围，也不意味着节省空间。"));
    }
    private static List<Edit> edits(String sql){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+") || !(OfflineInput.single(sql) instanceof CreateTable t)
                || SelectGuard.list(t.getColumnDefinitions()).isEmpty() || t.getSelect()!=null)throw unsupported();
        var columns=new HashSet<String>();
        for(var col:t.getColumnDefinitions()){
            if(!columns.add(col.getColumnName()))throw unsupported();
            if(SelectGuard.list(col.getColumnSpecs()).stream().anyMatch("ZEROFILL"::equalsIgnoreCase))throw unsupported();
        }
        var result=new ArrayList<Edit>();
        Token sep=t.getTable().getASTNode().jjtGetLastToken().next;
        if(!is(sep,"("))throw unsupported();
        do{
            Token name=sep.next;
            if(name==null || name.kind==0)throw unsupported();
            Token type=name.next;
            if(columns.remove(name.image) && (is(type,"INT") || is(type,"INTEGER") || is(type,"BIGINT"))){
                boolean big=is(type,"BIGINT");
                if(is(type.next,"(")){
                    var width=type.next.next;
                    if(width==null || !width.image.matches("[0-9]+") || !is(width.next,")"))throw unsupported();
                    if(big?!width.image.equals("20"):!Set.of("10","11").contains(width.image))
                        result.add(edit(sql,width,big?"20":"10"));
                }else if(big)result.add(edit(sql,type,type.image+"(20)"));
            }
            int depth=0;
            for(sep=name;sep!=null && sep.kind!=0;sep=sep.next){
                if(depth==0 && (is(sep,",") || is(sep,")")))break;
                if(is(sep,"("))depth++;
                if(is(sep,")"))depth--;
            }
        }while(is(sep,","));
        if(!is(sep,")") || !columns.isEmpty())throw unsupported();
        return result;
    }
    private static Edit edit(String sql,Token token,String replacement){
        var span=new Evidence.Span(token.absoluteBegin-1,token.absoluteEnd-1);
        if(!sql.substring(span.start(),span.end()).equals(token.image))throw unsupported();
        return new Edit(Evidence.sql(span,"integer_width_token",token.image,"sql"),replacement);
    }
    private static boolean is(Token t,String s){return t!=null && s.equalsIgnoreCase(t.image);}
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持可确认列定义且不含 ZEROFILL 的单条 CREATE TABLE。");}
}
