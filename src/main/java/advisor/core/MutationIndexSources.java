package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.upsert.*;
import static advisor.core.SelectGuard.list;

/** Read-side AST nodes of one write. Never execute/reparse a write as a SELECT. */
final class MutationIndexSources {
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("不支持此写语句的离线索引分析形态。");}
    static List<ParsedQuery> blocks(String original,boolean requireBound){
        if(original==null || original.contains("/*!") || original.contains("/*+"))throw unsupported();
        // Only the target-list prefix changes; all read-side token positions stay original.
        String sql=JoinedWritePreview.normalizeUsingDelete(original);
        var blocks=new ArrayList<PlainSelect>();
        String expected=switch(OfflineInput.single(sql)){
            case Update u -> {
                var js=list(u.getStartJoins());
                if(!js.isEmpty() && (u.getLimit()!=null || !list(u.getOrderByElements()).isEmpty()))throw unsupported();
                var owners=JoinedWritePreview.owners(u.getTable(),js);
                var view=view(u.getTable(),js,u.getWhere(),u.getOrderByElements(),u.getLimit());
                blocks.add(view);
                yield "UPDATE "+SelectGuard.indexTables(u.getTable(),js)+" SET "+JoinedWritePreview.assignments(u,owners,!js.isEmpty())+
                        SelectGuard.indexConditions(view);
            }
            case Delete d -> {
                var js=list(d.getJoins());
                var owners=JoinedWritePreview.owners(d.getTable(),js);
                String targets=list(d.getTables()).isEmpty()?"":JoinedWritePreview.targets(d,owners)+" ";
                if(!js.isEmpty() && targets.isEmpty() || (!targets.isEmpty() || !js.isEmpty()) &&
                        (d.getLimit()!=null || !list(d.getOrderByElements()).isEmpty()))throw unsupported();
                var view=view(d.getTable(),js,d.getWhere(),d.getOrderByElements(),d.getLimit());
                blocks.add(view);
                yield "DELETE "+targets+"FROM "+SelectGuard.indexTables(d.getTable(),js)+SelectGuard.indexConditions(view);
            }
            case Insert i -> insert(sql,"INSERT",i.getTable(),list(i.getColumns()),i.getSelect(),blocks);
            case Upsert u when u.getUpsertType()==UpsertType.REPLACE ->
                    insert(sql,"REPLACE",u.getTable(),list(u.getColumns()),u.getSelect(),blocks);
            default -> throw unsupported();
        };
        SelectGuard.requireIndexText(sql,expected,requireBound);
        return blocks.stream().map(p->new ParsedQuery(original,p)).toList();
    }
    private static PlainSelect view(Table t,List<Join> js,Expression where,List<OrderByElement> order,Limit limit){
        var p=new PlainSelect();
        p.setSelectItems(List.of());p.setFromItem(t);p.setJoins(js);
        p.setWhere(where);p.setOrderByElements(order);p.setLimit(limit);
        return p;
    }
    private static String insert(String sql,String verb,Table dest,List<Column> targets,Select source,List<PlainSelect> blocks){
        if(source==null || dest.getAlias()!=null)throw unsupported();
        var cols=new StringJoiner(",","(",")");
        for(var c:targets){
            if(c.getTable()!=null)throw unsupported();
            cols.add(SelectGuard.id(c.getColumnName()));
        }
        String head=verb+" INTO "+SelectGuard.indexTables(dest,List.of())+(targets.isEmpty()?"":cols.toString())+" ";
        int width;String text;
        if(source instanceof Values values && values.getASTNode()!=null){
            var t=values.getASTNode().jjtGetFirstToken();
            if(!"VALUES".equalsIgnoreCase(t.image) && !"VALUE".equalsIgnoreCase(t.image))throw unsupported();
            width=InsertColumns.literalRowWidth(t.next,true);
            text=(String)OfflineInput.fragment(sql,source).value();
        }else{
            var read=SelectGuard.indexReadShape(source,blocks);width=read.width();text=read.text();
        }
        if(!targets.isEmpty() && width>=0 && targets.size()!=width)throw unsupported();
        return head+text;
    }
}
