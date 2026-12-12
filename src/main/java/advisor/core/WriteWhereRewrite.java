package advisor.core;

import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.update.Update;

/** Only edit the original, validated outer WHERE. No synthetic SELECT or offset translation. */
final class WriteWhereRewrite {
    static OfflineSqlCandidate apply(String sql,boolean removeConstants){
        var where=predicate(sql);
        var candidate=removeConstants?ConstantFilter.removeWhere(sql,where,null):PredicateParentheses.removeWhere(sql,where);
        predicate(candidate.candidateSql());
        return candidate;
    }
    static Expression predicate(String sql){
        return target(sql,OfflineInput.single(sql),false).where();
    }
    record Target(Table table,Expression where){}
    static Target target(String sql,Statement stmt,boolean allowLimit){
        var target=switch(stmt){
            case Update u when u.getTable()!=null && (allowLimit || u.getLimit()==null) && u.getFromItem()==null &&
                    SelectGuard.list(u.getJoins()).isEmpty() && SelectGuard.list(u.getStartJoins()).isEmpty() &&
                    SelectGuard.list(u.getWithItemsList()).isEmpty() && u.getReturningClause()==null && u.getOutputClause()==null -> new Target(u.getTable(),u.getWhere());
            case Delete d when d.getTable()!=null && (allowLimit || d.getLimit()==null) && SelectGuard.list(d.getTables()).isEmpty() &&
                    SelectGuard.list(d.getJoins()).isEmpty() && SelectGuard.list(d.getUsingList()).isEmpty() &&
                    SelectGuard.list(d.getWithItemsList()).isEmpty() && d.getReturningClause()==null && d.getOutputClause()==null -> new Target(d.getTable(),d.getWhere());
            default -> throw new IllegalArgumentException("仅修改无 LIMIT 的单表 UPDATE/DELETE 顶层 WHERE。");
        };
        var where=target.where();
        if(where==null)throw new IllegalArgumentException("写语句没有可修改的 WHERE。");
        var span=ParsedQuery.extent(sql,where);
        if(!SelectGuard.tokens(sql.substring(span.start(),span.end())).equals(SelectGuard.tokens(SelectGuard.predicateExpr(where))))
            throw new IllegalArgumentException("无法完整确认写语句谓词。");
        return target;
    }
}
