package advisor.core;

import java.util.List;
import java.util.regex.Pattern;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.truncate.Truncate;

/** Offline DDL alternative, deliberately not an equivalent transactional rewrite. */
final class TruncateRewrite {
    private static final Pattern PREFIX=Pattern.compile("(?i)([ \\t\\r\\n]*)DELETE[ \\t\\r\\n]+FROM[ \\t\\r\\n]+");
    private static final String NAME="(?:[A-Za-z_][A-Za-z_0-9]*|`[A-Za-z_][A-Za-z_0-9]*`)";
    static OfflineSqlCandidate preview(String sql,boolean acceptsDdl){
        if(!acceptsDdl)throw new IllegalArgumentException("需要明确接受 TRUNCATE 的 DDL 语义；不能将其视为事务等价替代。");
        if(!(OfflineInput.single(sql) instanceof Delete d) || d.getWhere()!=null || d.getLimit()!=null ||
                d.getTable()==null || d.getTable().getAlias()!=null)throw unsupported();
        var target=OfflineInput.fragment(sql,d.getTable());
        String name=(String)target.value();
        var prefix=PREFIX.matcher(sql.substring(0,target.span().start()));
        String tail=sql.substring(target.span().end());
        if(!prefix.matches() || !name.matches(NAME+"(?:\\."+NAME+")?") || !name.equals(d.getTable().getFullyQualifiedName())
                || !tail.matches("\\s*;?\\s*"))throw unsupported();
        String candidate=prefix.group(1)+"TRUNCATE TABLE "+name+tail;
        if(!(OfflineInput.single(candidate) instanceof Truncate tr) || !name.equals(tr.getTable().getFullyQualifiedName()))throw unsupported();
        return new OfflineSqlCandidate("truncate",candidate,"PENDING_VALIDATION",List.of(target),
                List.of("调用方已核实目标确需整表清空，可以接受隐式提交、不可按 DELETE 回滚、自增起点重置和不触发 DELETE 触发器。",
                        "须另行核实外键引用、DDL 权限、元数据锁与受影响行数约定。本工具没有连接，不执行候选。"));
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅接受无修饰、无条件的单条 DELETE FROM [schema.]table。");}
}
