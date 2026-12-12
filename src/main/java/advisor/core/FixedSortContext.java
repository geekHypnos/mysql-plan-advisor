package advisor.core;

import java.util.List;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.OrderByElement;

/** Statement-wide spelling checks, deliberately independent of column resolution. */
final class FixedSortContext {
    private String qualifier;
    private Boolean ascending;
    private Expression firstColumn, firstSort;
    private boolean qualifierReported, directionReported, indexOrderReported;
    void column(String sql,Expression term,List<Finding> out){
        if(qualifierReported || !(term instanceof Column c) || c.getColumnName().startsWith("\""))return;
        String name=c.getTable()==null?"":TableUniqueness.unquote(c.getTable().getName());
        if(firstColumn==null){firstColumn=c;qualifier=name;}
        else if(!qualifier.equals(name)){
            report(sql,"CLA.006",firstColumn,c,"分组或排序列使用了不同的表限定名。",
                    "固定版比较语句内的限定名，未限定也算一种；这不证明涉及不同物理表。",out);
            qualifierReported=true;
        }
    }
    void order(String sql,OrderByElement term,List<Finding> out){
        var e=term.getExpression();
        column(sql,e,out);
        if(directionReported)return;
        boolean asc=!term.isAscDescPresent() || term.isAsc();
        if(firstSort==null){firstSort=e;ascending=asc;}
        else if(ascending!=asc){
            report(sql,"CLA.007",firstSort,e,"语句中的排序项出现了两种方向。",
                    "两项可能属于不同查询块；请核对各块的业务顺序，不据此调整索引或改写 SQL。",out);
            directionReported=true;
        }
    }
    // This callback compares the last ASCII-space-delimited word in each
    // comma fragment of ONE printed order list, not the ordering directions.
    void indexOrder(String sql,List<OrderByElement> terms,List<Finding> out){
        if(indexOrderReported)return;
        String previous="";Expression previousExpr=null;
        for(var term:terms){
            var e=term.getExpression();
            String printed=sortText(sql,e);
            boolean omitDirection=e instanceof NullValue || e instanceof Function f &&
                    !f.getMultipartName().isEmpty() && "rand".equalsIgnoreCase(TableUniqueness.unquote(f.getMultipartName().getLast()));
            if(!omitDirection)printed+=term.isAscDescPresent() && !term.isAsc()?" desc":" asc";
            for(var part:printed.split(",",-1)){
                String word=part.substring(part.lastIndexOf(' ')+1);
                if(!previous.isEmpty() && !previous.equals(word)){
                    var location=OfflineInput.fragment(sql,e);
                    var evidence=previousExpr==e?List.of(location):List.of(OfflineInput.fragment(sql,previousExpr),location);
                    out.add(new Finding("KEY.008",Finding.Severity.INFO,"排序文本命中固定版索引方向规则。",evidence,
                            "函数或引号内的逗号也可能触发；请用 EXPLAIN 核对访问路径，不据此生成索引 DDL。"));
                    indexOrderReported=true;return;
                }
                previous=word;previousExpr=e;
            }
        }
    }
    static String sortText(String sql,Expression e){
        if(e instanceof StringValue value && (value.getPrefix()==null || value.getPrefix().isEmpty()) ||
                e instanceof Column c && c.getTable()==null && c.getColumnName().startsWith("\"")){
            String decoded=FixedPredicateCallback.value(sql,e);
            if(decoded!=null)return "'"+decoded.replace("\\","\\\\").replace("'","\\'")+"'";
        }
        if(e instanceof NullValue)return "null";
        if(e instanceof CastExpression c && !c.isImplicitCast() && c.getColDataType()!=null)
            return "convert("+sortText(sql,c.getLeftExpression())+", "+c.getColDataType()+")";
        if(e instanceof Function f && f.getParameters()!=null){
            var args=new java.util.StringJoiner(", ");
            for(var arg:f.getParameters())args.add(sortText(sql,arg));
            return TableUniqueness.unquote(f.getName())+"("+(f.isDistinct()?"distinct ":"")+args+")";
        }
        if(e instanceof Function f && f.getMultipartName().size()==1)return TableUniqueness.unquote(f.getName())+"()";
        return e.toString();
    }
    private static void report(String sql,String code,Expression first,Expression other,String message,String advice,List<Finding> out){
        out.add(new Finding(code,Finding.Severity.INFO,message,
                List.of(OfflineInput.fragment(sql,first),OfflineInput.fragment(sql,other)),advice));
    }
}
