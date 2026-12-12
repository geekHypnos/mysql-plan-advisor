package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.select.*;

/** DISTINCT over visible rows is redundant if every part of a proven non-null key is projected. */
final class DistinctStar {
    static OfflineSqlCandidate remove(Connection c,String sql) throws SQLException {
        return removeWith(new StarExpansion.Metadata(c),sql);
    }
    static OfflineSqlCandidate removeWith(StarExpansion.Metadata metadata,String sql)throws SQLException{
        var plan=prepare(sql);
        if(metadata.borrowed==null)throw new IllegalArgumentException("该规则需要当前会话的表元数据；离线不推断。");
        return plan.apply(metadata);
    }
    static StarExpansion.Prepared prepare(String sql){
        if(!(OfflineInput.single(sql) instanceof PlainSelect p))throw unsupported();
        return prepare(sql,p);
    }
    static OfflineSqlCandidate previewUnproven(String sql){
        if(sql==null || sql.length()>10000 || !(OfflineInput.single(sql) instanceof PlainSelect p))throw unsupported();
        prepare(sql,p); // same AST checks; never invokes the metadata closure
        if(p.getSelectItems().size()!=1 || !(p.getSelectItem(0).getExpression() instanceof AllColumns))throw unsupported();
        var star=p.getSelectItem(0).getASTNode();
        var start=p.getASTNode().jjtGetFirstToken().next.absoluteBegin-1;
        var end=star.jjtGetLastToken().absoluteEnd-1;
        var original=sql.substring(start,end);
        if(!original.matches("(?i)DISTINCT\\s*(?:[A-Z_][A-Z_0-9]*\\s*\\.\\s*)?\\*"))throw unsupported();
        var candidate=sql.substring(0,start)+"*"+sql.substring(end);
        SelectGuard.parseOnline(candidate);
        return new OfflineSqlCandidate("distinctstar",candidate,"SEMANTICS_CHANGE_PREVIEW",
                List.of(Evidence.sql(new Evidence.Span(start,end),"distinct_star",original,"sql")),
                List.of("没有读取唯一键或证明投影唯一；移除 DISTINCT 可能返回重复行。仅供离线对照，不执行。"));
    }
    private static void rejectInvalidCount(PlainSelect p){
        for(var item:p.getSelectItems()){
            if(item.getExpression() instanceof Function f && "COUNT".equalsIgnoreCase(f.getName()) && f.isDistinct()
                    && f.getParameters()!=null && f.getParameters().stream().anyMatch(AllColumns.class::isInstance))
                throw new IllegalArgumentException("MySQL 的 COUNT(DISTINCT *) 不接受通配符参数；它不是 SELECT DISTINCT *，读取唯一键也不能修复。");
        }
    }
    static StarExpansion.Prepared prepare(String sql,PlainSelect p){
        rejectInvalidCount(p);
        if(p.getDistinct()==null ||
                !(p.getFromItem() instanceof Table t) ||
                !SelectGuard.list(p.getJoins()).isEmpty() || p.getGroupBy()!=null || p.getLimit()!=null)throw unsupported();
        boolean wildcard=false,qualified=false,hasExpanded=false;
        var namedColumns=new ArrayList<String>();
        for(var item:p.getSelectItems()){
            if(item.getExpression() instanceof AllColumns star){
                if(item.getAlias()!=null)throw unsupported();
                if(star instanceof AllTableColumns scoped){
                    StarExpansion.bind(scoped.getTable(),List.of(t));
                    qualified=true;
                }else if(item!=p.getSelectItem(0))throw unsupported();
                wildcard=true;
            }else if(item.getExpression() instanceof Column col){
                String name=col.getColumnName();
                if(name.startsWith("`")){
                    // Accept the exact owner spelling emitted by STAR_TO_COLUMNS, not
                    // an arbitrary quoted expression or a same-named table in a different schema.
                    String quoted=VisibleColumns.quote(TableUniqueness.unquote(name));
                    if(!quoted.equals(name) || !col.getFullyQualifiedName().equals(StarExpansion.qualifier(t)+"."+quoted))throw unsupported();
                    namedColumns.add(quoted);hasExpanded=true;
                }else{
                    if(col.getTable()!=null)StarExpansion.bind(col.getTable(),List.of(t));
                    namedColumns.add(VisibleColumns.quote(name));
                }
            }else throw unsupported();
        }
        if(!wildcard && !hasExpanded || wildcard && hasExpanded)throw unsupported();
        var first=p.getASTNode().jjtGetFirstToken();
        var distinct=first.next;
        if(!"SELECT".equalsIgnoreCase(first.image) || distinct==null || !"DISTINCT".equalsIgnoreCase(distinct.image) ||
                distinct.next!=p.getSelectItem(0).getASTNode().jjtGetFirstToken())throw unsupported();
        var span=new Evidence.Span(distinct.absoluteBegin-1,distinct.absoluteEnd-1);
        String candidate=sql.substring(0,span.start())+sql.substring(span.end());
        var checked=hasExpanded?SelectGuard.parseForPredicateRewrite(candidate,true):qualified?SelectGuard.parseForStarExpansion(candidate):SelectGuard.parseOnline(candidate);
        if(ColumnResolver.resolve(checked,Map.of()).blockCount()!=1)throw unsupported();
        boolean expanded=hasExpanded;
        return metadata->build(metadata,t,namedColumns,expanded,candidate,span,distinct.image);
    }
    private static OfflineSqlCandidate build(StarExpansion.Metadata metadata,Table table,List<String> namedColumns,boolean hasExpanded,
            String candidate,Evidence.Span span,String modifier)throws SQLException{
        String ddl=metadata.definition(table);
        if(!(OfflineInput.mutation(ddl) instanceof CreateTable def))throw unsupported();
        var keys=TableUniqueness.keys(def).stream().filter(key->key.primary() || key.columns().stream()
                .map(col->TableUniqueness.membershipDomain(def,col))
                .allMatch(domain->domain!=null && domain.notNull())).toList();
        if(keys.isEmpty())throw new IllegalArgumentException("未找到能证明投影无重复的非空唯一键，保留去重操作。");
        var visible=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        visible.addAll(metadata.columns(table));
        if(!visible.containsAll(namedColumns))throw unsupported();
        if(hasExpanded){
            var projected=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            projected.addAll(namedColumns);
            // Never grant a DISTINCT proof based on an unprojected or invisible key.
            if(!projected.equals(visible))throw unsupported();
        }
        if(keys.stream().noneMatch(key->key.columns().stream().allMatch(col->visible.contains(VisibleColumns.quote(col)))))
            throw unsupported();
        return new OfflineSqlCandidate("distinctstar",candidate,"PENDING_VALIDATION",
                List.of(Evidence.sql(span,"removed_modifier",modifier,"sql")),
                List.of("当前 InnoDB 表的完整主键或已证实非空的唯一键出现在可见投影中；表定义变化后须重新验证。"));
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持无分页、含基础表星号或其完整可见列展开式的单表 DISTINCT 投影，且须证明可见列包含完整且非空的唯一标识。");}
}
