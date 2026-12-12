package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** Mirror fixed RuleNoDeterministicGroupby, not MySQL's functional-dependency analysis. */
final class FixedGroupedColumns {
    private Column missing;
    private PlainSelect star;
    private static class Columns extends ExpressionVisitorAdapter<Void>{
        final Map<String,Column> seen=new LinkedHashMap<>();
        @Override public <S> Void visit(Column c,S context){seen.putIfAbsent(TableUniqueness.unquote(c.getColumnName()),c);return null;}
        @Override public <S> Void visit(Function f,S context){return null;} // FindColumn skips function arguments
    }
    void accept(PlainSelect block,boolean mayContainStar){
        if(star!=null)return;
        missing=null; // the fixed walk replaces its two column lists at each SELECT
        if(block.getGroupBy()==null || block.getGroupBy().getGroupByExpressionList()==null)return;
        var groups=new Columns();
        for(var k:block.getGroupBy().getGroupByExpressionList())if(k instanceof Expression e)e.accept(groups,null);
        if(groups.seen.isEmpty())return;
        // Deliberately a rendering test, not AllColumns: multiplication matches too,
        // but "t.*" and a nonfinal "*," do not match the upstream substring.
        if(mayContainStar&&block.toString().contains(" * ")){star=block;return;}
        var projected=new Columns();for(var item:block.getSelectItems())item.getExpression().accept(projected,null);
        for(var e:projected.seen.entrySet())if(!groups.seen.containsKey(e.getKey())){missing=e.getValue();break;}
    }
    void finish(String sql,List<Finding> hits){
        if(star==null&&missing==null)return;
        var span=OfflineInput.fragment(sql,star!=null?star:missing).span();
        hits.add(new Finding("RES.001",Finding.Severity.WARNING,"固定版分组列名检查命中。",
                List.of(Evidence.sql(span,"fixed_group_column_check",true,"sql")),
                "该兼容检查忽略函数参数、表归属与函数依赖，不证明结果不确定，也不授权修改 GROUP BY。"));
    }
}
