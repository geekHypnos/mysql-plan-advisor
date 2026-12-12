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
    private boolean countTables, insertProjection;
    private final java.util.Set<PlainSelect> unionTails=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final java.util.Set<Object> globalOrderTerms=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private boolean unorderedGroupReported, unorderedLimitReported;
    private boolean randomReported, offsetReported, groupLiteralReported, orderLiteralReported;
    private boolean inspectSelectFilters, missingWhereHandled, havingReported;
    private java.util.Set<String> schemaKeys;
    private SimpleNode explicitJoin;
    private java.util.Set<String> duplicateNames; // fixed callback; null when disabled or already reported
    private FixedGroupedColumns fixedGroups;
    private FixedGroupAliasCallback fixedGroupExpression;
    private FixedComparisonOperand fixedComparison;
    private FixedSortContext fixedSort;
    private FixedSysdate fixedClock;
    private FixedPredicateCallback fixedPredicates;
    // The pinned RuleIn callback returns one code per statement. A matching
    // comparison prunes its own subtree, but later siblings may replace it.
    private boolean fixedReview, skipNestedIn;
    private Finding lastIn;
    private int score=1; // GetSubqueryDepth counts the statement root plus every subquery.
    private boolean functionReported, negativeReported, indexHintReported, mixedJoinReported, countCommaReported;
    private net.sf.jsqlparser.schema.Table simpleDeleteTarget;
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
        inspect(sql,statement,anchor,findings,limits,false);
    }
    static void inspect(String sql,Statement statement,ASTNodeAccess anchor,List<Finding> findings,ReviewLimits limits,boolean fixed){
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
        if(fixed && (read || write))review.schemaKeys=new java.util.HashSet<>();
        if(fixed && review.countTables)review.duplicateNames=new java.util.HashSet<>();
        if(statement instanceof net.sf.jsqlparser.statement.update.Update update)
            review.sources(update.getTable(),update.getStartJoins());
        if(statement instanceof net.sf.jsqlparser.statement.delete.Delete delete)
            review.sources(delete.getTable(),delete.getJoins());
        if(review.maxRootAndSubqueries==0)review.excessBlocks(anchor.getASTNode());
        review.insertProjection=statement instanceof net.sf.jsqlparser.statement.insert.Insert ||
                statement instanceof net.sf.jsqlparser.statement.upsert.Upsert;
        if(statement instanceof net.sf.jsqlparser.statement.delete.Delete d && SelectGuard.list(d.getTables()).isEmpty()
                && SelectGuard.list(d.getUsingList()).isEmpty())review.simpleDeleteTarget=d.getTable();
        review.fixedReview=fixed;
        review.inspectSelectFilters=fixed && (read || write);
        // RuleNoWhere stops at an unfiltered write root. Its separate HAVING
        // callback still visits all read-side blocks.
        review.missingWhereHandled=(statement instanceof net.sf.jsqlparser.statement.update.Update u && u.getWhere()==null)
                || (statement instanceof net.sf.jsqlparser.statement.delete.Delete d && d.getWhere()==null);
        if(fixed){review.fixedGroups=new FixedGroupedColumns();review.fixedComparison=new FixedComparisonOperand();}
        if(fixed && (read || write)){
            review.fixedGroupExpression=new FixedGroupAliasCallback();
            review.fixedSort=new FixedSortContext();
            review.fixedPredicates=new FixedPredicateCallback();
            if(statement instanceof PlainSelect select)
                review.fixedPredicates.inspect(sql,select.getWhere(),true,findings);
        }
        if(fixed && statement instanceof net.sf.jsqlparser.statement.update.Update u)
            review.fixedOrdering(u.getOrderByElements(),u.getLimit(),null);
        if(fixed && statement instanceof net.sf.jsqlparser.statement.delete.Delete d)
            review.fixedOrdering(d.getOrderByElements(),d.getLimit(),null);
        if(fixed && (read || write) && sql.contains("sysdate"))
            review.fixedClock=new FixedSysdate(root);
        review.walk(root,false,false,read || write);
        if(review.fixedClock!=null)review.fixedClock.finish(sql,findings);
        if(review.explicitJoin!=null){
            if(statement instanceof net.sf.jsqlparser.statement.update.Update || statement instanceof net.sf.jsqlparser.statement.delete.Delete)
                review.add("JOI.007",review.explicitJoin,"写入语句中含显式连接（可位于子查询）。","核对连接匹配范围，不据此断定写入多张表。");
            if(review.schemaKeys.size()>1)
                review.add("JOI.008",review.explicitJoin,"语句含显式连接，并出现多个库名标记。","未限定表名、隐式 dual 和派生表可能产生默认库标记；不能据此确认跨物理库访问。");
        }
        if(review.lastIn!=null)findings.add(review.lastIn);
        if(review.fixedGroupExpression!=null)review.fixedGroupExpression.finish(sql,findings);
        if(fixed)review.fixedGroups.finish(sql,findings);
    }
    // Pinned SOAR counts distinct unqualified table names across the whole
    // statement, not joins in just one query block. Top-level UNION is excluded.
    private void sources(FromItem first,List<Join> joins){
        if(!countTables && schemaKeys==null)return;
        source(first);
        for(var join:SelectGuard.list(joins)){
            if(schemaKeys!=null && explicitJoin==null && !join.isSimple())explicitJoin=join.getASTNode();
            source(join.getRightItem());
        }
    }
    private void source(FromItem item){
        if(item instanceof ParenthesedFromItem group)sources(group.getFromItem(),group.getJoins());
        if(schemaKeys!=null){
            if(item instanceof net.sf.jsqlparser.schema.Table table){
                schemaKeys.add(TableUniqueness.unquote(table.getSchemaName()));
                sameAlias(table.getName(),table.getAlias(),table.getASTNode(),true);
            }
            else if(item instanceof ParenthesedSelect || item==null)schemaKeys.add("");
        }
        if(!countTables)return;
        if(item instanceof net.sf.jsqlparser.schema.Table table)
            countTable(TableUniqueness.unquote(table.getName()),table.getASTNode());
    }
    private String reviewName(String name){
        var id=TableUniqueness.unquote(name);
        return id.indexOf('\ue000')>=0 && sql.indexOf('\ue000')<0?id.replace("\ue000\ue000","`"):id;
    }
    // Fixed ALI.003 compares decoded names, not qualified strings or column bindings.
    private void sameAlias(String name,net.sf.jsqlparser.expression.Alias alias,SimpleNode node,boolean table){
        if(alias==null || node==null || name==null)return;
        String raw=alias.getName();
        String value=FixedVitessWords.stringValue(raw);
        if(!reviewName(name).equals(value==null?reviewName(raw):value))return;
        var end=node.jjtGetLastToken();
        // The table AST node normally ends before its alias. Include it only
        // if its actual token follows the name (with an optional AS).
        if(table){
            var token=end.next;
            if(token!=null && token.image.equalsIgnoreCase("AS"))token=token.next;
            if(token!=null && raw.equals(token.image))end=token;
        }
        var span=new Evidence.Span(node.jjtGetFirstToken().absoluteBegin-1,end.absoluteEnd-1);
        findings.add(new Finding("ALI.003",Finding.Severity.INFO,"别名与原名称相同。",
                List.of(Evidence.sql(span,"same_alias",true,"sql")),"核对是否需要该别名。"));
    }
    private void countTable(String name,SimpleNode anchor){
        duplicate(name,anchor);
        if(tableNames.add(name) && tableNames.size()-1==maxTables)
            add("JOI.005",anchor,"整条语句引用的不同表名超过 "+maxTables+" 个。",
                    "计数包括子查询；自连接和跨库同名引用不重复计数。结合计划核对连接开销。");
    }
    private void duplicate(String name,SimpleNode anchor){
        if(duplicateNames!=null && !duplicateNames.add(name)){
            add("JOI.002",anchor,"同一语句多次引用同一未限定表名（无 FROM 的 SELECT 按 dual 计）。",
                    "规则不区分 schema；同名不证明是同一物理表，也不证明可以删除连接。");
            duplicateNames=null;
        }
    }
    private void indexHint(net.sf.jsqlparser.schema.Table table,SimpleNode name){
        var hint=table.getIndexHint();
        if(table==simpleDeleteTarget || hint==null || !"INDEX".equalsIgnoreCase(hint.getIndexQualifier()) ||
                SelectGuard.list(hint.getIndexNames()).isEmpty())return;
        var token=name.jjtGetLastToken().next;
        if(table.getAlias()!=null && token!=null){
            if(token.image.equalsIgnoreCase("AS"))token=token.next;
            if(token==null || !token.image.equalsIgnoreCase(table.getAlias().getName()))return;
            token=token.next;
        }
        if(token==null || !token.image.equalsIgnoreCase(hint.getAction()))return;
        int start=token.absoluteBegin-1;
        token=token.next;
        if(token==null || !token.image.equalsIgnoreCase("INDEX") || token.next==null || !token.next.image.equals("("))return;
        token=token.next.next;
        while(token!=null && !token.image.equals(")"))token=token.next;
        if(token==null)return;
        var span=new Evidence.Span(start,token.absoluteEnd-1);
        findings.add(new Finding("ARG.010",Finding.Severity.INFO,"显式指定了索引列表。",
                List.of(Evidence.sql(span,"index_hint",true,"sql")),"比较当前数据分布下有无提示的计划；不自动删除索引提示。"));
        indexHintReported=true;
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
    // Each comma ends a direct FROM operand. A parenthesized table group is
    // neither a bare table/derived SELECT nor a direct explicit join.
    private static boolean mixedJoin(PlainSelect block){
        FromItem first=block.getFromItem();
        boolean joined=false, hasJoin=false, hasSimple=false;
        for(var join:SelectGuard.list(block.getJoins())){
            if(!join.isSimple()){joined=true;continue;}
            hasJoin|=joined;
            hasSimple|=!joined && (first instanceof net.sf.jsqlparser.schema.Table || first instanceof ParenthesedSelect);
            first=join.getRightItem();
            joined=false;
        }
        return (hasJoin || joined) && (hasSimple || !joined &&
                (first instanceof net.sf.jsqlparser.schema.Table || first instanceof ParenthesedSelect));
    }
    // Vitess checks the formatted FuncExpr, not COUNT's DISTINCT flag or arity.
    private static boolean fixedCountComma(SimpleNode function){
        var first=function.jjtGetFirstToken();
        if(first==null)return false;
        var name=TableUniqueness.unquote(first.image);
        if(!name.regionMatches(true,0,"count",0,5))return false;
        if(first.next!=null && first.next.image.equals(".") && first.image.startsWith("`") &&
                (!name.matches("[a-zA-Z_][a-zA-Z0-9_]*") || FixedVitessWords.keyword(name)))return false;
        for(var t=first;t!=null;t=t.next){
            if(t.image.contains(","))return true; // includes quoted values and identifiers, excludes comments
            // CAST is printed as convert(expr, type); a LIMIT offset as offset, count.
            if(t.image.equalsIgnoreCase("CAST") && t.next!=null && t.next.image.equals("("))return true;
            if(t.image.equalsIgnoreCase("OFFSET") && t.next!=null && t.next.image.matches("[0-9]+|\\?"))return true;
            if((t.image.equalsIgnoreCase("SUBSTR") || t.image.equalsIgnoreCase("SUBSTRING")) &&
                    t.next!=null && t.next.image.equals("(")){
                int depth=0;
                for(var v=t.next;v!=null;v=v.next){
                    if(v.image.equals("("))depth++;
                    else if(v.image.equals(")") && --depth==0)break;
                    else if(depth==1 && v.image.equalsIgnoreCase("FROM"))return true;
                    if(v==function.jjtGetLastToken())break;
                }
            }
            if(t==function.jjtGetLastToken())break;
        }
        return false;
    }
    private boolean literalKey(net.sf.jsqlparser.expression.Expression e,String code){
        if(FixedPredicateCallback.value(sql,e)==null)return false;
        var span=OfflineInput.fragment(sql,e).span();
        // Some numeric tokens consume trailing whitespace in JSqlParser.
        int end=span.end();
        while(end>span.start() && Character.isWhitespace(sql.charAt(end-1)))end--;
        var evidence=Evidence.sql(new Evidence.Span(span.start(),end),"literal_key",true,"sql");
        findings.add(new Finding(code,Finding.Severity.INFO,"分组或排序项直接使用字面值或参数。",
                List.of(evidence),"区分投影序号、常量和参数；未确认绑定前不删除或替换该项。"));
        return true;
    }
    private void fixedOrdering(List<OrderByElement> order,Limit limit,Offset separate){
        fixedGroupExpression.order(sql,SelectGuard.list(order));
        fixedSort.indexOrder(sql,SelectGuard.list(order),findings);
        for(var term:SelectGuard.list(order))fixedSort.order(sql,term,findings);
        if(!orderLiteralReported)for(var term:SelectGuard.list(order)){
            if(literalKey(term.getExpression(),"CLA.005")){orderLiteralReported=true;break;}
        }
        if(!randomReported)for(var term:SelectGuard.list(order)){
            if(!(term.getExpression() instanceof Function f) || f.getASTNode()==null)continue;
            var names=f.getMultipartName();
            if(names==null || names.isEmpty() || !"rand".equals(TableUniqueness.unquote(names.getLast())))continue;
            add("CLA.002",f.getASTNode(),"排序项直接调用名为 rand 的函数。",
                    "检查实际排序行数和抽样要求；仅凭函数名称不判断成本或自动替换。");
            randomReported=true;break;
        }
        if(offsetReported || limit==null)return;
        var offset=separate!=null?separate.getOffset():limit.getOffset();
        var raw=FixedPredicateCallback.value(sql,offset);
        if(raw==null || !raw.matches("[+-]?[0-9]+"))return;
        try{
            if(Long.parseLong(raw)>1000){
                findings.add(new Finding("CLA.003",Finding.Severity.INFO,"分页偏移超过固定阈值 1000。",
                        List.of(OfflineInput.fragment(sql,offset)),"核对实际读取量；不直接将跳页改为游标分页。"));
                offsetReported=true;
            }
        }catch(NumberFormatException overflow){/* The pinned callback requires a successful signed Atoi. */}
    }
    private void missingOrder(PlainSelect block){
        // An unparenthesized final UNION arm may carry global clauses in the
        // Java tree. They are neither branch order nor branch limit in Vitess.
        boolean globalTail=unionTails.contains(block);
        if(!globalTail && !SelectGuard.list(block.getOrderByElements()).isEmpty())return;
        if(!unorderedGroupReported && block.getGroupBy()!=null){
            add("CLA.008",block.getASTNode(),"该查询块的 GROUP BY 没有显式排序。",
                    "分组不保证返回顺序；仅在业务要求稳定顺序时才指定 ORDER BY。");
            unorderedGroupReported=true;
        }
        if(!unorderedLimitReported && !globalTail && block.getLimit()!=null){
            add("RES.002",block.getASTNode(),"该查询块的 LIMIT 没有显式排序。",
                    "如需稳定选择行，请指定能打破并列的排序条件；任意抽取时无需补排序。");
            unorderedLimitReported=true;
        }
    }
    private void fixedFilters(PlainSelect block){
        if(!missingWhereHandled && block.getWhere()==null && block.getFromItem()!=null){
            boolean bareDual=block.getFromItem() instanceof net.sf.jsqlparser.schema.Table table
                    && table.getAlias()==null && table.getIndexHint()==null && SelectGuard.list(block.getJoins()).isEmpty()
                    && (table.getFullyQualifiedName().equalsIgnoreCase("dual") || table.getFullyQualifiedName().equals("`dual`"));
            if(!bareDual){
                add("CLA.001",block.getASTNode(),"查询块未指定 WHERE。","仅在业务需要过滤时增加条件；这不是全表扫描的证据。");
                missingWhereHandled=true;
            }
        }
        if(!havingReported && block.getHaving()!=null){
            add("CLA.013",block.getHaving().getASTNode(),"查询块含 HAVING。","仅非聚合且语义等价的条件可考虑前移；不能机械替换 HAVING。");
            havingReported=true;
        }
    }
    private void walk(SimpleNode node,boolean inside,boolean filtered,boolean queryTerms){
        // JSqlParser attaches global sort expressions to the final arm's token
        // tree even when the semantic owner is the UNION. Skip the exact AST
        // objects, never same-spelled predicates in an arm or a nested SELECT.
        if(globalOrderTerms.contains(node.jjtGetValue()))return;
        if(inspectSelectFilters && node.jjtGetValue() instanceof SetOperationList set && !set.getSelects().isEmpty()){
            if(set.getSelects().getLast() instanceof PlainSelect tail)unionTails.add(tail);
            for(var term:SelectGuard.list(set.getOrderByElements()))globalOrderTerms.add(term.getExpression());
        }
        if(fixedClock!=null)fixedClock.visit(node.jjtGetValue(),sql);
        // Fixed Union.walkSubtree visits branches, not the global ORDER BY/LIMIT.
        if(inspectSelectFilters && node.jjtGetValue() instanceof PlainSelect ordered && !unionTails.contains(ordered))
            fixedOrdering(ordered.getOrderByElements(),ordered.getLimit(),ordered.getOffset());
        if(inspectSelectFilters && node.jjtGetValue() instanceof net.sf.jsqlparser.expression.MySQLGroupConcat gc)
            fixedOrdering(gc.getOrderByElements(),null,null);
        if(node.getId()==JJTPLAINSELECT && node.jjtGetValue() instanceof PlainSelect block){
            queryTerms=true;filtered=block.getWhere()!=null;
            if(inspectSelectFilters)for(var projection:block.getSelectItems())
                if(projection.getExpression() instanceof Column c)
                    sameAlias(c.getColumnName(),projection.getAlias(),projection.getASTNode(),false);
            if(fixedGroupExpression!=null)fixedGroupExpression.collect(block);
            if(inspectSelectFilters && block.getGroupBy()!=null &&
                    block.getGroupBy().getGroupByExpressionList()!=null &&
                    !(block.getGroupBy().getGroupByExpressionList() instanceof ParenthesedExpressionList<?>)){
                for(var key:block.getGroupBy().getGroupByExpressionList()){
                    if(key instanceof net.sf.jsqlparser.expression.Expression e){
                        fixedSort.column(sql,e,findings);
                        if(!groupLiteralReported)groupLiteralReported=literalKey(e,"CLA.004");
                    }
                }
            }
            if(fixedReview && countTables && block.getFromItem()==null)countTable("dual",node);
            sources(block.getFromItem(),block.getJoins());
            if(fixedReview && !mixedJoinReported && mixedJoin(block)){
                add("JOI.001",node,"同一查询块的 FROM 并列了独立表项与显式 JOIN。","复核连接优先级和 ON 条件的可见范围。");
                mixedJoinReported=true;
            }
            if(insertProjection)for(var projection:block.getSelectItems()){
                if(projection.getExpression() instanceof AllColumns && projection.getASTNode()!=null)
                    add("COL.001",projection.getASTNode(),"写入语句的读取部分包含通配符。","核对来源投影和目标列的顺序；仅作静态诊断，不执行写入。");
            }
            if(inspectSelectFilters){fixedFilters(block);missingOrder(block);}
            else if(!fixedReview && mutation)checkMissingWhere(sql,block,findings);
            if(fixedGroups!=null)fixedGroups.accept(block,sql.indexOf('*')>=0);
            else GroupedProjectionReview.firstUncovered(block).ifPresent(expr->add("RES.001",expr.getASTNode(),
                    "分组查询的投影包含未显式分组的列或通配符。",
                    "核对唯一键、等值约束及函数依赖，确认每组只有一个预期值；离线诊断不判定查询非法，也不自动添加 GROUP BY 列。"));
        }
        if(fixedPredicates!=null){
            fixedPredicates.inspect(sql,node.jjtGetValue(),false,findings);
            if(node.jjtGetValue() instanceof PlainSelect select)fixedPredicates.inspect(sql,select.getWhere(),false,findings);
        }
        if(queryTerms && fixedComparison!=null){
            var operand=fixedComparison.inspect(node.jjtGetValue());
            if(operand!=null){
                var evidence=OfflineInput.fragment(sql,operand);
                findings.add(new Finding("FUN.001",Finding.Severity.INFO,"固定版比较规则命中非简单操作数。",List.of(evidence),
                        "检查表达式所处位置以及实际执行计划；不表示存在过滤列、未使用索引或发生全表扫描。"));
                fixedComparison=null; // the registered callback emits at most one item per statement
            }
        }
        if(fixedReview && queryTerms && !countCommaReported && node.getId()==JJTFUNCTION &&
                node.jjtGetValue() instanceof Function && fixedCountComma(node)){
            add("DIS.002",node,"固定版匹配到以 count 开头且格式化后含逗号的函数。",
                    "核对聚合的参数和 NULL 语义；该文本条件并不能证明存在多列 DISTINCT，不自动改写。");
            countCommaReported=true;
        }
        if(!fixedReview && mutation && queryTerms && node.getId()==JJTFUNCTION && node.jjtGetValue() instanceof Function clock
                && "SYSDATE".equalsIgnoreCase(clock.getName()))
            add("FUN.004",node,"写入表达式调用 SYSDATE。","核对实际执行时刻与语句开始时间的差异；不自动替换。");
        if(filtered && node.getId()==JJTFUNCTION && node.jjtGetValue() instanceof Function f && simpleCount(f))
            add("FUN.002",node,"COUNT 所在查询块带有 WHERE 条件。","检查过滤后的访问路径与扫描行数；不能仅凭 COUNT 断定慢，也不要改变其 NULL 语义。");
        if(queryTerms && fixedReview && !indexHintReported && node.getId()==JJTTABLENAME &&
                node.jjtGetValue() instanceof net.sf.jsqlparser.schema.Table hinted)indexHint(hinted,node);
        if(queryTerms && fixedReview && !negativeReported){
            // Vitess RuleNot checks ComparisonExpr.Operator, not general boolean negation.
            ASTNodeAccess negative=null;
            if(node.getId()==JJTINEXPRESSION && node.jjtGetValue() instanceof InExpression in && in.isNot())negative=in;
            if(node.getId()==JJTLIKEEXPRESSION && node.jjtGetValue() instanceof LikeExpression l && l.isNot() &&
                    (l.getLikeKeyWord()==LikeExpression.KeyWord.LIKE || l.getLikeKeyWord()==LikeExpression.KeyWord.REGEXP ||
                    l.getLikeKeyWord()==LikeExpression.KeyWord.RLIKE))negative=l;
            if(negative!=null){
                findings.add(new Finding("ARG.011",Finding.Severity.INFO,"比较谓词使用否定匹配。",
                        List.of(OfflineInput.fragment(sql,negative)),"核对 NULL 语义和选择性；不机械改写。"));
                negativeReported=true;
            }
        }
        if(queryTerms && fixedReview && node.getId()==JJTLIKEEXPRESSION && node.jjtGetValue() instanceof LikeExpression like){
            var code=FixedPredicateCallback.likeCode(sql,like);
            if(code!=null)findings.add(new Finding(code,Finding.Severity.INFO,"固定版 SOAR 的 LIKE 操作数规则命中。",
                    List.of(OfflineInput.fragment(sql,like)),"只检查模式首尾或操作数类型；中间仍可有通配符，不据此改写为等号。"));
        }
        if(node.getId()==JJTLIKEEXPRESSION && node.jjtGetValue() instanceof LikeExpression like &&
                (like.getLikeKeyWord()==LikeExpression.KeyWord.REGEXP || like.getLikeKeyWord()==LikeExpression.KeyWord.RLIKE)
                && like.getLeftExpression() instanceof Column col && SourceTokenReview.idName(col.getColumnName()))
            add("LIT.003",col.getASTNode(),"对 ID 列执行正则匹配。","核对是否在单列中查找多个 ID；若只是标量字符串标识，不据此拆表。");
        boolean previousSkip=skipNestedIn;
        if(queryTerms && !skipNestedIn && node.getId()==JJTINEXPRESSION && node.jjtGetValue() instanceof InExpression in &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> values){
            boolean hasNull=values.stream().anyMatch(NullValue.class::isInstance);
            if(hasNull)
                inFinding("ARG.004",node,"IN 列表含 NULL。","命中非空值仍可为真，未匹配时可能为 UNKNOWN；注意 NOT IN 语义。");
            if(!(fixedReview && hasNull) && !in.isNot() && values.size()>maxInItems)
                inFinding("ARG.005",node,"IN 列表超过 "+maxInItems+" 项。","检查访问方式和估算行数，不假定必然全表扫描。");
        }
        if(isSubquery(node)){
            inside=true;
            filtered=false; // A set operation in this subquery has no inherited WHERE.
            if(++score==2)add("SUB.001",node,"语句包含子查询。","检查计划是否物化或使用半连接；比较 JOIN 候选前先核对重复、NULL 和标量多行语义。");
            if(fixedReview && score==2)add("JOI.006",node,"固定版将子查询列为 JOIN 改写的审查点。",
                    "先核对重复行、NULL 和关联条件，不自动改写；此提示不代表 JOIN 更快。");
            if(score-1==maxRootAndSubqueries)excessBlocks(node);
        }
        if(inside && !functionReported && node.getId()==JJTFUNCTION){
            functionReported=true;
            add("SUB.006",node,"子查询中调用了函数。","检查函数位置、筛选与聚合开销；函数本身不证明查询相关或低效。");
        }
        for(int i=0;i<node.jjtGetNumChildren();i++)walk((SimpleNode)node.jjtGetChild(i),inside,filtered,queryTerms);
        skipNestedIn=previousSkip;
    }
    private void inFinding(String code,SimpleNode node,String message,String recommendation){
        if(!fixedReview){add(code,node,message,recommendation);return;}
        lastIn=new Finding(code,Finding.Severity.INFO,message,List.of(OfflineInput.fragment(sql,node)),recommendation);
        skipNestedIn=true;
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
