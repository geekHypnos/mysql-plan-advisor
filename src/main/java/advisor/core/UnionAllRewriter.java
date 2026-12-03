package advisor.core;

import java.util.*;
import net.sf.jsqlparser.statement.select.*;

/** Only follow set operands, not subqueries inside an operand's FROM, scalar expressions or filters. */
final class UnionAllRewriter {
    static OfflineSqlCandidate rewrite(String sql,boolean duplicatesAccepted){
        if(!duplicatesAccepted)throw new IllegalArgumentException("需要明确接受重复行及其数量变化。");
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))
            throw new IllegalArgumentException("不处理可执行注释或 hint。");
        var original=scan(sql);
        if(original.edits.isEmpty())throw new IllegalArgumentException("没有可替换的 UNION 去重运算符。");
        var out=new StringBuilder(sql);
        for(var e:original.edits.reversed()){
            var s=e.span();
            if("UNION".equalsIgnoreCase((String)e.value()))out.insert(s.end()," ALL");
            else out.replace(s.start(),s.end(),"ALL");
        }
        var candidate=out.toString();
        var after=scan(candidate);
        if(!after.edits.isEmpty() || !after.shape.toString().contentEquals(original.shape))
            throw new IllegalArgumentException("候选未通过集合运算复检。");
        return new OfflineSqlCandidate("unionall",candidate,"PENDING_VALIDATION",original.edits,
                List.of("调用方允许保留分支内和分支间的重复行，且不依赖原去重产生的行数或隐式顺序。"));
    }
    private final String sql;
    private final List<Evidence> edits=new ArrayList<>();
    private final StringBuilder shape=new StringBuilder();
    private UnionAllRewriter(String sql){this.sql=sql;}
    private static UnionAllRewriter scan(String sql){
        if(!(OfflineInput.single(sql) instanceof Select select))throw unsupported();
        var tree=new UnionAllRewriter(sql);
        tree.visit(select,0);
        if(tree.shape.indexOf("U")<0)throw unsupported();
        return tree;
    }
    private void visit(Select s,int depth){
        if(s==null || depth>64 || s.getLimit()!=null ||
                s.getLimitBy()!=null || s.getOffset()!=null || s.getFetch()!=null || s.getForMode()!=null || s.getForClause()!=null)
            throw unsupported();
        // CTE definitions feed the result but are not operands of its UNION.
        // In particular, never change deduplication inside a shared definition.
        for(var item:SelectGuard.list(s.getWithItemsList())){
            if(item.isRecursive() || item.isMaterialized() ||
                    !(item.getParenthesedStatement() instanceof ParenthesedSelect))throw unsupported();
            shape.append('W');
        }
        if(s instanceof ParenthesedSelect p){
            shape.append('(');visit(p.getSelect(),depth+1);shape.append(')');return;
        }
        if(s instanceof PlainSelect p){
            if(!SelectGuard.list(p.getIntoTables()).isEmpty() || p.getIntoTempTable()!=null || p.getTop()!=null)throw unsupported();
            shape.append('L');return;
        }
        if(!(s instanceof SetOperationList set) || set.getSelects()==null || set.getOperations()==null ||
                set.getSelects().size()<2 || set.getOperations().size()+1!=set.getSelects().size())throw unsupported();
        shape.append('[');
        for(int i=0;i<set.getSelects().size();i++){
            var branch=set.getSelects().get(i);
            visit(branch,depth+1);
            if(i==set.getOperations().size())break;
            if(!(set.getOperations().get(i) instanceof UnionOp u))throw unsupported();
            shape.append('U');
            if(!u.isAll())locate(branch,u);
        }
        shape.append(']');
    }
    private void locate(Select branch,UnionOp op){
        // UnionOp spans may overlap; the first token after its left operand identifies this separator.
        var node=branch.getASTNode();
        if(node==null || node.jjtGetLastToken()==null)throw unsupported();
        var t=node.jjtGetLastToken().next;
        if(t==null || !"UNION".equalsIgnoreCase(t.image))throw unsupported();
        if(op.isDistinct()){
            t=t.next;
            if(t==null || !"DISTINCT".equalsIgnoreCase(t.image))throw unsupported();
        }
        int start=t.absoluteBegin-1,end=t.absoluteEnd-1;
        if(start<0 || end>sql.length() || end<=start || !sql.substring(start,end).equals(t.image)
                || !edits.isEmpty() && edits.getLast().span().end()>start)throw unsupported();
        edits.add(Evidence.sql(new Evidence.Span(start,end),"set_operator_token",t.image,"sql"));
    }
    private static IllegalArgumentException unsupported(){
        return new IllegalArgumentException("仅支持可定位的无分页 UNION 操作数；不处理混合集合、递归或非普通查询 CTE、写入或锁定子句。");
    }
}
