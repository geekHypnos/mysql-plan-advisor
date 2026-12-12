package advisor.core;

import java.util.*;
import java.util.regex.Pattern;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.statement.select.*;

/** Upstream compares rendered names across the whole statement. This is expressly NOT SQL name resolution. */
final class FixedGroupAliasCallback {
    private static final Pattern COMPUTATION=Pattern.compile("[a-z0-9]\\(|[^a-z0-9_,.` ()]",Pattern.CASE_INSENSITIVE);
    private final Map<String,SelectItem<?>> projections=new LinkedHashMap<>();
    private final Keys grouping=new Keys(), ordering=new Keys();
    private static final class Keys {
        final List<Column> names=new ArrayList<>();
        Expression computation;
        void examine(Expression e,String text){
            if(computation==null && COMPUTATION.matcher(text).find())computation=e;
            if(e instanceof Column c && c.getTable()==null)names.add(c);
        }
    }
    void order(String sql,List<OrderByElement> items){
        for(var item:items){
            var e=item.getExpression();
            ordering.examine(e,FixedSortContext.sortText(sql,e));
        }
    }
    void collect(PlainSelect block){
        for(var item:block.getSelectItems()){
            if(item.getAlias()!=null&&COMPUTATION.matcher(item.getExpression().toString()).find())
                projections.putIfAbsent(TableUniqueness.unquote(item.getAlias().getName()),item);
        }
        if(block.getGroupBy()!=null&&block.getGroupBy().getGroupByExpressionList()!=null)
            for(var e:block.getGroupBy().getGroupByExpressionList())
                if(e instanceof Expression term)grouping.examine(term,term.toString());
    }
    void finish(String sql,List<Finding> hits){
        finish(sql,hits,grouping,"CLA.010","分组","fixed_group_alias_text");
        finish(sql,hits,ordering,"CLA.009","排序","fixed_order_alias_text");
    }
    private void finish(String sql,List<Finding> hits,Keys keys,String code,String label,String metric){
        if(hits.stream().anyMatch(f->f.code().equals(code)))return;
        if(keys.computation!=null){
            hits.add(new Finding(code,Finding.Severity.INFO,label+"键的表达式文本命中固定规则。",
                    List.of(OfflineInput.fragment(sql,keys.computation)),"核对实际计划；这不证明必须排序或扫描更多行。"));
            return;
        }
        for(var key:keys.names){
            var projection=projections.get(TableUniqueness.unquote(key.getColumnName()));if(projection==null)continue;
            var use=OfflineInput.fragment(sql,key);var def=OfflineInput.fragment(sql,projection);
            hits.add(new Finding(code,Finding.Severity.INFO,label+"名与计算投影的别名文本相同。",
                    List.of(Evidence.sql(use.span(),metric,true,"sql"),def),
                    "固定规则只匹配名称；不证明列归属。需要表定义与查询块绑定才能判断实际"+label+"表达式。"));
            return; // one rule in the upstream report
        }
    }
}
