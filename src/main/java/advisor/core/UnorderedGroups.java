package advisor.core;

import java.util.*;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.util.TablesNamesFinder;

/** Explicit request only: changing group output order is not a measured speedup. */
final class UnorderedGroups extends TablesNamesFinder<Void> {
    private record Edit(int at,String text){}
    private final String sql;
    private final List<Evidence> anchors=new ArrayList<>();
    private final List<Edit> edits=new ArrayList<>();
    private final Map<PlainSelect,SetOperationList> bareArms=new IdentityHashMap<>();
    private int groups,unions;
    private UnorderedGroups(String sql){this.sql=sql;}

    static OfflineSqlCandidate rewrite(String sql,boolean acceptsUnordered){
        if(!acceptsUnordered)throw new IllegalArgumentException("需要明确接受分组结果无序。");
        var pass=scan(sql);
        if(pass.anchors.isEmpty())throw new IllegalArgumentException("没有缺少 ORDER BY 的可处理分组。");
        pass.anchors.sort(Comparator.comparingInt(e->e.span().end()));
        pass.edits.sort(Comparator.comparingInt(Edit::at).reversed());
        var out=new StringBuilder(sql);
        for(var edit:pass.edits)out.insert(edit.at(),edit.text());
        String candidate=out.toString();
        var after=scan(candidate);
        if(!after.anchors.isEmpty() || after.groups!=pass.groups || after.unions!=pass.unions)throw unsupported();
        return new OfflineSqlCandidate("orderbynull",candidate,"PENDING_VALIDATION",pass.anchors,
                List.of("业务不依赖分组输出顺序。是否减少排序须按目标 MySQL 版本和实际计划验证。"));
    }
    private static UnorderedGroups scan(String sql){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+") || !(OfflineInput.single(sql) instanceof Select s))throw unsupported();
        var v=new UnorderedGroups(sql);
        v.getTables((Statement)s);
        return v;
    }
    private static void requireUnpaged(Select s){
        if(s.getLimit()!=null || s.getLimitBy()!=null || s.getOffset()!=null || s.getFetch()!=null ||
                s.getForMode()!=null || s.getForClause()!=null)throw unsupported();
    }
    @Override public <S> Void visit(ParenthesedSelect p,S context){
        requireUnpaged(p);return super.visit(p,context);
    }
    @Override public <S> Void visit(SetOperationList set,S context){
        requireUnpaged(set);
        if(set.getOperations().stream().anyMatch(op->!(op instanceof UnionOp)))throw unsupported();
        unions+=set.getOperations().size();
        for(var arm:set.getSelects())if(arm instanceof PlainSelect plain)bareArms.put(plain,set);
        return super.visit(set,context);
    }
    @Override public <S> Void visit(PlainSelect p,S context){
        requireUnpaged(p);
        if(p.getTop()!=null || p.getIntoTempTable()!=null || !SelectGuard.list(p.getIntoTables()).isEmpty())throw unsupported();
        if(p.getGroupBy()!=null)groups++;
        if(p.getGroupBy()!=null && SelectGuard.list(p.getOrderByElements()).isEmpty()){
            var block=p.getASTNode();
            if(block==null)throw unsupported();
            var last=block.jjtGetLastToken();
            var keys=p.getGroupBy().getGroupByExpressionList();
            if(keys==null || keys.isEmpty() || !(keys.getLast() instanceof net.sf.jsqlparser.expression.Expression key))throw unsupported();
            var end=p.getHaving()!=null?p.getHaving().getASTNode():key.getASTNode();
            if(end==null || end.jjtGetLastToken()==null)throw unsupported();
            boolean wrap=bareArms.containsKey(p);
            // A branch node may include tokens from a set-level tail. The last
            // actual HAVING/group expression is a better insertion point, but only
            // when the immediately following token is a known branch boundary.
            var anchor=end.jjtGetLastToken();
            if(wrap?!branchBoundary(anchor.next,bareArms.get(p)):anchor!=last)throw unsupported();
            if(wrap){
                var first=block.jjtGetFirstToken();
                if(first==null || !"SELECT".equalsIgnoreCase(first.image))throw unsupported();
                edits.add(new Edit(span(first).start(),"("));
            }
            var at=span(anchor);
            anchors.add(Evidence.sql(at,"insert_after",anchor.image,"sql"));
            edits.add(new Edit(at.end(),wrap?" ORDER BY NULL)":" ORDER BY NULL"));
        }
        return super.visit(p,context);
    }
    private static boolean branchBoundary(Token next,SetOperationList set){
        if(next==null || next.kind==0 || ";".equals(next.image) || ")".equals(next.image) || "UNION".equalsIgnoreCase(next.image))return true;
        return !SelectGuard.list(set.getOrderByElements()).isEmpty() && "ORDER".equalsIgnoreCase(next.image) &&
                next.next!=null && "BY".equalsIgnoreCase(next.next.image);
    }
    private Evidence.Span span(Token t){
        int a=t.absoluteBegin-1,b=t.absoluteEnd-1;
        if(a<0 || b>sql.length() || a>=b || !sql.substring(a,b).equals(t.image))throw unsupported();
        return new Evidence.Span(a,b);
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("不处理分页、锁定、非 UNION 集合、写入或无法定位分组边界的查询。");}
}
