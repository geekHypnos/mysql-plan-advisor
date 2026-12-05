package advisor.core;

import java.util.List;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.parser.SimpleNode;
import static net.sf.jsqlparser.parser.CCJSqlParserTreeConstants.*;

/** Inspect the original parse tree: ORDER BY, SELECT-list and DML expressions share this path. */
final class QueryExpressionReview {
    private final int maxRootAndSubqueries;
    private final int maxTables;
    private final java.util.Set<String> tableNames=new java.util.HashSet<>();
    private boolean countTables;
    private int score=1; // GetSubqueryDepth counts the statement root plus every subquery.
    private boolean functionReported;
    private final List<Finding> findings;
    private final String sql;
    private final boolean mutation;
    private final int maxInItems;
    private QueryExpressionReview(String sql,List<Finding> findings,boolean mutation,ReviewLimits limits){
        this.maxTables=limits.get(ReviewLimits.Limit.JOIN_TABLES);
        this.maxRootAndSubqueries=limits.get(ReviewLimits.Limit.ROOT_AND_SUBQUERIES);
        this.sql=sql;this.findings=findings;this.mutation=mutation;this.maxInItems=limits.get(ReviewLimits.Limit.IN_ITEMS);
    }

    static void inspect(String sql,Statement statement,ASTNodeAccess anchor,List<Finding> findings,ReviewLimits limits){
        // OfflineInput already enforces one statement. DML has no AST link on the
        // statement object itself; its target table links into the very same tree.
        var root=anchor.getASTNode();
        if(root==null)return;
        while(root.jjtGetParent() instanceof SimpleNode parent)root=parent;
        boolean read=statement instanceof net.sf.jsqlparser.statement.select.Select;
        boolean write=statement instanceof net.sf.jsqlparser.statement.update.Update || statement instanceof net.sf.jsqlparser.statement.delete.Delete
                || statement instanceof net.sf.jsqlparser.statement.insert.Insert || statement instanceof net.sf.jsqlparser.statement.upsert.Upsert;
        var review=new QueryExpressionReview(sql,findings,!read,limits);
        Select rootSelect=statement instanceof Select select?select:null;
        while(rootSelect instanceof ParenthesedSelect p)rootSelect=p.getSelect();
        review.countTables=(read || write) && !(rootSelect instanceof SetOperationList);
        if(statement instanceof net.sf.jsqlparser.statement.update.Update update)
            review.sources(update.getTable(),update.getStartJoins());
        if(statement instanceof net.sf.jsqlparser.statement.delete.Delete delete)
            review.sources(delete.getTable(),delete.getJoins());
        if(review.maxRootAndSubqueries==0)review.excessBlocks(anchor.getASTNode());
        review.walk(root,false,false,read || write);
    }
    // Pinned SOAR counts distinct unqualified table names across the whole
    // statement, not joins in just one query block. Top-level UNION is excluded.
    private void sources(FromItem first,List<Join> joins){
        if(!countTables)return;
        source(first);
        for(var join:SelectGuard.list(joins))source(join.getRightItem());
    }
    private void source(FromItem item){
        if(item instanceof ParenthesedFromItem group)sources(group.getFromItem(),group.getJoins());
        if(item instanceof net.sf.jsqlparser.schema.Table table && tableNames.add(TableUniqueness.unquote(table.getName()))
                && tableNames.size()-1==maxTables)
            add("JOI.005",table.getASTNode(),"整条语句引用的不同表名超过 "+maxTables+" 个。",
                    "计数包括子查询；自连接和跨库同名引用不重复计数。结合计划核对连接开销。");
    }
    private void excessBlocks(SimpleNode node){
        add("SUB.004",node,"根节点加子查询个数已超过 "+maxRootAndSubqueries+"。","检查这些查询块的实际执行策略；此计数不是嵌套层数或连接深度。");
    }
    private static boolean isSubquery(SimpleNode node){
        if(node.getId()==JJTLATERALSUBSELECT)return true;
        if(node.getId()!=JJTPARENTHESEDSELECT || node.jjtGetParent()==null)return false;
        // The same wrapper is also used to delimit CTEs, UNION branches and redundant parentheses.
        return switch(node.jjtGetParent().getId()){
            case JJTFROMITEM, JJTPRIMARYEXPRESSION, JJTINEXPRESSION, JJTREGULARCONDITION -> true;
            default -> false;
        };
    }
    private static boolean simpleCount(Function f){
        if(!"COUNT".equalsIgnoreCase(f.getName()) || f.isDistinct() || f.getParameters()==null || f.getParameters().size()!=1)return false;
        var arg=f.getParameters().getFirst();
        return arg instanceof Column || arg instanceof AllColumns || arg instanceof LongValue;
    }
    private void walk(SimpleNode node,boolean inside,boolean filtered,boolean queryTerms){
        if(node.getId()==JJTPLAINSELECT && node.jjtGetValue() instanceof PlainSelect block){
            queryTerms=true;filtered=block.getWhere()!=null;
            sources(block.getFromItem(),block.getJoins());
            if(mutation)checkMissingWhere(sql,block,findings);
            GroupedProjectionReview.firstUncovered(block).ifPresent(expr->add("RES.001",expr.getASTNode(),
                    "分组查询的投影包含未显式分组的列或通配符。",
                    "核对唯一键、等值约束及函数依赖，确认每组只有一个预期值；离线诊断不判定查询非法，也不自动添加 GROUP BY 列。"));
        }
        if(mutation && queryTerms && node.getId()==JJTFUNCTION && node.jjtGetValue() instanceof Function clock
                && "SYSDATE".equalsIgnoreCase(clock.getName()))
            add("FUN.004",node,"写入表达式调用 SYSDATE。","核对实际执行时刻与语句开始时间的差异；不自动替换。");
        if(filtered && node.getId()==JJTFUNCTION && node.jjtGetValue() instanceof Function f && simpleCount(f))
            add("FUN.002",node,"COUNT 所在查询块带有 WHERE 条件。","检查过滤后的访问路径与扫描行数；不能仅凭 COUNT 断定慢，也不要改变其 NULL 语义。");
        if(node.getId()==JJTLIKEEXPRESSION && node.jjtGetValue() instanceof LikeExpression like &&
                (like.getLikeKeyWord()==LikeExpression.KeyWord.REGEXP || like.getLikeKeyWord()==LikeExpression.KeyWord.RLIKE)
                && like.getLeftExpression() instanceof Column col && SourceTokenReview.idName(col.getColumnName()))
            add("LIT.003",col.getASTNode(),"对 ID 列执行正则匹配。","核对是否在单列中查找多个 ID；若只是标量字符串标识，不据此拆表。");
        if(queryTerms && node.getId()==JJTINEXPRESSION && node.jjtGetValue() instanceof InExpression in &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> values){
            if(values.stream().anyMatch(NullValue.class::isInstance))
                add("ARG.004",node,"IN 列表含 NULL。","命中非空值仍可为真，未匹配时可能为 UNKNOWN；注意 NOT IN 语义。");
            if(!in.isNot() && values.size()>maxInItems)
                add("ARG.005",node,"IN 列表超过 "+maxInItems+" 项。","检查访问方式和估算行数，不假定必然全表扫描。");
        }
        if(isSubquery(node)){
            inside=true;
            filtered=false; // A set operation in this subquery has no inherited WHERE.
            if(++score==2)add("SUB.001",node,"语句包含子查询。","检查计划是否物化或使用半连接；比较 JOIN 候选前先核对重复、NULL 和标量多行语义。");
            if(score-1==maxRootAndSubqueries)excessBlocks(node);
        }
        if(inside && !functionReported && node.getId()==JJTFUNCTION){
            functionReported=true;
            add("SUB.006",node,"子查询中调用了函数。","检查函数位置、筛选与聚合开销；函数本身不证明查询相关或低效。");
        }
        for(int i=0;i<node.jjtGetNumChildren();i++)walk((SimpleNode)node.jjtGetChild(i),inside,filtered,queryTerms);
    }
    static void checkMissingWhere(String sql,PlainSelect block,List<Finding> findings){
        if(block.getWhere()==null && block.getFromItem()!=null && !(block.getFromItem() instanceof net.sf.jsqlparser.schema.Table t
                && t.getFullyQualifiedName().equalsIgnoreCase("dual") && SelectGuard.list(block.getJoins()).isEmpty()))
            findings.add(new Finding("CLA.001",Finding.Severity.INFO,"查询块未指定 WHERE。",
                    List.of(OfflineInput.fragment(sql,block)),"若业务需要全部输入，则无需添加过滤；这不是全表扫描的计划证据。"));
    }
    private void add(String code,SimpleNode node,String message,String recommendation){
        findings.add(new Finding(code,Finding.Severity.INFO,message,List.of(OfflineInput.fragment(sql,node)),recommendation));
    }
}
