package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.upsert.*;

/** Produces a read-side query, not a simulation of writes, locks, or triggers. */
final class DmlPreview {
    static OfflineSqlCandidate create(String sql){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))
            throw new IllegalArgumentException("Executable comments and hints are not supported");
        var evidence=new ArrayList<Evidence>();
        var notes=new ArrayList<>(List.of("仅预览读取路径，不是写入计划或等价替代；不模拟写锁、约束、触发器、赋值表达式和受影响行数。"));
        sql=JoinedWritePreview.normalizeUsingDelete(sql);
        var stmt=OfflineInput.single(sql);
        if(stmt instanceof Insert i){
            if(present(i.getWithItemsList()) || i.getOutputClause()!=null || i.getReturningClause()!=null)throw unsupported();
            return insertSource(sql,i.getTable(),i.getSelect(),notes);
        }
        if(stmt instanceof Upsert u && u.getUpsertType()==UpsertType.REPLACE)
            return insertSource(sql,u.getTable(),u.getSelect(),notes);
        String candidate=switch(stmt){
            case Update u -> {
                if(present(u.getJoins()) || u.getFromItem()!=null ||
                    present(u.getWithItemsList()) || u.getReturningClause()!=null || u.getOutputClause()!=null)
                    throw unsupported();
                if(present(u.getStartJoins())){
                    if(present(u.getOrderByElements()) || u.getLimit()!=null)throw unsupported();
                    yield JoinedWritePreview.update(sql,u,evidence);
                }
                yield source(sql,u.getTable(),u.getWhere(),u.getOrderByElements(),u.getLimit(),evidence);
            }
            case Delete d -> {
                if(present(d.getUsingList()) ||
                    present(d.getWithItemsList()) || d.getOutputClause()!=null || d.getReturningClause()!=null)
                    throw unsupported();
                if(present(d.getTables()) || present(d.getJoins())){
                    if(!present(d.getTables()) || !present(d.getJoins()) || present(d.getOrderByElements()) || d.getLimit()!=null)throw unsupported();
                    yield JoinedWritePreview.delete(sql,d,evidence);
                }
                yield source(sql,d.getTable(),d.getWhere(),d.getOrderByElements(),d.getLimit(),evidence);
            }
            case PlainSelect p -> {evidence.add(OfflineInput.fragment(sql,p));yield sql;}
            default -> throw unsupported();
        };
        SelectGuard.parse(candidate);
        return new OfflineSqlCandidate("dml2select",candidate,"ACCESS_PREVIEW_ONLY",evidence,notes);
    }
    private static OfflineSqlCandidate insertSource(String sql,Table target,Select source,List<String> notes){
        if(source==null || source.getASTNode()==null)throw unsupported();
        var fragment=OfflineInput.fragment(sql,source);
        if(!sql.substring(fragment.span().end()).matches("\\s*;?\\s*"))throw unsupported();
        if(source instanceof Values){
            var first=source.getASTNode().jjtGetFirstToken();
            if(!"VALUES".equalsIgnoreCase(first.image) && !"VALUE".equalsIgnoreCase(first.image))throw unsupported();
            InsertColumns.literalRowWidth(first.next,true);
            notes.add("字面量 VALUES 无显式来源查询；仅返回占位 SELECT，不估算写入或默认值求值成本。");
            return new OfflineSqlCandidate("dml2select","SELECT 1 FROM DUAL","ACCESS_PREVIEW_ONLY",
                    List.of(OfflineInput.fragment(sql,target)),notes);
        }
        String text=(String)fragment.value();
        SelectGuard.dmlSourceWidth(text,source,false);
        if(source instanceof PlainSelect p && p.getFromItem() instanceof Table t && t.getSchemaName()==null
                && t.getAlias()==null && "DUAL".equalsIgnoreCase(t.getName())){
            var token=t.getASTNode().jjtGetFirstToken();
            int at=token.absoluteBegin-1-fragment.span().start();
            if(text.startsWith(token.image,at) && "DUAL".equalsIgnoreCase(token.image))
                text=text.substring(0,at)+"dual"+text.substring(at+4);
        }
        return new OfflineSqlCandidate("dml2select",text,"ACCESS_PREVIEW_ONLY",List.of(fragment),notes);
    }
    private static boolean present(List<?> list){return list!=null && !list.isEmpty();}
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("当前无法保留该语句的读取范围。");}
    private static String source(String sql,Table table,Expression where,List<OrderByElement> order,Limit limit,List<Evidence> evidence){
        if(table==null)throw unsupported();
        evidence.add(OfflineInput.fragment(sql,table));
        var out=new StringBuilder("SELECT * FROM ").append(table);
        if(where!=null){
            var e=OfflineInput.fragment(sql,where);
            evidence.add(e);out.append(" WHERE ").append(e.value());
        }
        if(present(order)){
            var terms=new StringJoiner(", ");
            for(var o:order){
                var e=OfflineInput.fragment(sql,o.getExpression());evidence.add(e);
                terms.add(e.value()+(o.isAscDescPresent()?(o.isAsc()?" ASC":" DESC"):""));
            }
            out.append(" ORDER BY ").append(terms);
        }
        if(limit!=null)out.append(' ').append(limit.toString().strip());
        return out.toString();
    }
}
