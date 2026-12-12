package advisor.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.expression.operators.arithmetic.*;
import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.util.TablesNamesFinder;

/** Advisory only: parsed statements from this path never reach an executor. */
final class OfflineReview extends TablesNamesFinder<Void> {
    private final String sql;
    private final ReviewLimits limits;
    private int distinctCount;
    private boolean reviewOr;
    private final List<Finding> hits=new ArrayList<>();

    private OfflineReview(String sql,ReviewLimits limits){this.sql=sql;this.limits=limits;}

    private boolean fixedSoarReview;
    private PlainSelect root;
    static List<Finding> review(String sql,ReviewLimits limits){return review(sql,limits,false);}
    static List<Finding> review(String sql,ReviewLimits limits,boolean fixedSoarReview){
        var into=FileTransferReview.select(sql);
        if(into!=null && into.file()!=null)return List.of(into.file());
        if(!((into!=null ? into.query() : fixedSoarReview ? FixedPredicateCallback.parseForReview(sql,OfflineInput::single) : OfflineInput.single(sql)) instanceof Select select))
            throw new IllegalArgumentException("Expected one SELECT");
        var reviewer=new OfflineReview(sql,limits);
        reviewer.fixedSoarReview=fixedSoarReview;reviewer.root=select instanceof PlainSelect p?p:null;
        if(fixedSoarReview && select instanceof SetOperationList set)reviewer.fixedUnion(set);
        if(fixedSoarReview && reviewer.root!=null)reviewer.fixedDistinctWords();
        reviewer.reviewOr=select instanceof PlainSelect;
        reviewer.getTables((net.sf.jsqlparser.statement.Statement)select);
        QueryExpressionReview.inspect(sql,select,select,reviewer.hits,limits,fixedSoarReview);
        SourceTokenReview.inspect(sql,reviewer.hits);
        return List.copyOf(reviewer.hits);
    }

    @Override public <S> Void visit(PlainSelect block,S context){
        blockStyle(block);
        selectPolicy(block);
        whereExpression(block.getWhere());
        if(block.getDistinct()!=null)distinct(block);
        if(!fixedSoarReview && block.getLimit()!=null && SelectGuard.list(block.getOrderByElements()).isEmpty())
            hit("RES.002",block,"LIMIT 未指定选择行的顺序。","需要稳定结果时使用唯一且明确的排序；任意采样可忽略。");
        if(!fixedSoarReview)QueryExpressionReview.checkMissingWhere(sql,block,hits);
        for(var item:block.getSelectItems())
            if(item.getExpression() instanceof AllColumns){
                if(item.getAlias()!=null)hit("ALI.002",item,"通配符投影指定了别名。","检查是否漏写了逗号或列名。");
                hit("COL.001",item,"投影包含通配符。","核对调用方需要的列，避免读取不需要的数据。");
            }
        if(block.getDistinct()!=null && block.getFromItem() instanceof Table && SelectGuard.list(block.getJoins()).isEmpty()
            && block.getSelectItem(0).getExpression() instanceof AllColumns)
            hit("DIS.003",block.getSelectItem(0),"单表通配符投影要求去重。","只有在唯一性得到证明时才能移除 DISTINCT。");
        if(block.getGroupBy()!=null && block.getGroupBy().getGroupByExpressionList()!=null)
            for(var e:block.getGroupBy().getGroupByExpressionList())
                if(!fixedSoarReview && computedGrouping(e))hit("CLA.010",(Expression)e,"按计算表达式分组。","结合执行计划检查分组开销。");
                else if(!fixedSoarReview && e instanceof Expression expr && literal(expr))hit("CLA.004",expr,"GROUP BY 使用字面量或投影序号。","若为投影序号，确认绑定后改用显式表达式。");
        if(!fixedSoarReview && block.getHaving()!=null)
            hit("CLA.013",block.getHaving(),"存在分组后过滤。","仅非聚合且语义等价的条件可考虑前移；不能机械替换 HAVING。");
        ordering(block);
        var result=super.visit(block,context);
        // TablesNamesFinder does not traverse every sort/group key; inspect these
        // expressions once for OR without rerunning unrelated findings.
        if(reviewOr){
            var visitor=new ExpressionVisitorAdapter<Void>(){
                @Override public <T> Void visit(net.sf.jsqlparser.expression.operators.conditional.OrExpression e,T ctx){
                    reportOr(e);return null;
                }
            };
            for(var o:SelectGuard.list(block.getOrderByElements()))o.getExpression().accept(visitor,context);
            if(block.getGroupBy()!=null && block.getGroupBy().getGroupByExpressionList()!=null)
                for(var key:block.getGroupBy().getGroupByExpressionList())if(key instanceof Expression e)e.accept(visitor,context);
        }
        return result;
    }
    private void selectPolicy(PlainSelect block){
        if(block.getMySqlSqlCalcFoundRows())
            hit("KWR.001",block,"SELECT 请求同时计算未分页行数。","若调用方需要总数，可比较独立计数方案；不要直接移除 FOUND_ROWS 契约。");
        var sources=new ArrayList<FromItem>();
        sources.add(block.getFromItem());
        var joins=SelectGuard.list(block.getJoins());
        for(var j:joins)sources.add(j.getRightItem());
        if(!fixedSoarReview && (block.getMySqlHintStraightJoin() || block.getMySqlSqlCacheFlag()!=null || joins.stream().anyMatch(Join::isStraight)
                || sources.stream().anyMatch(s->s instanceof Table t && t.getIndexHint()!=null)))
            hit("ARG.010",block,"显式指定了连接、索引或缓存提示。","比较当前版本和数据分布下有无提示的计划，不自动移除提示。");
        for(var item:block.getSelectItems()){
            LiteralReview.doubleQuotedExpression(sql,item.getExpression(),hits);
            if(item.getExpression() instanceof Function f && "SUM".equalsIgnoreCase(f.getName()) &&
                    f.getParameters()!=null && f.getParameters().size()==1 && (f.getParameters().getFirst() instanceof Column ||
                            f.getParameters().getFirst() instanceof LongValue || f.getParameters().getFirst() instanceof DoubleValue))
                hit("FUN.006",f,"SUM 的返回值可能为 NULL。","确认无输入或全部为空时调用方需要 NULL 还是零。");
        }
        if(fixedSoarReview)return; // fixed qualifier policy spans query blocks
        var owners=new java.util.HashSet<String>();
        for(var source:sources)if(source instanceof Table t){
            String owner=t.getAlias()==null?t.getName():t.getAlias().getName();
            if(!owners.add(owner))return; // ambiguous source name
        }
        var seen=new java.util.HashSet<String>();
        var terms=new ArrayList<Object>();
        if(block.getGroupBy()!=null && block.getGroupBy().getGroupByExpressionList()!=null)
            terms.addAll(block.getGroupBy().getGroupByExpressionList());
        for(var o:SelectGuard.list(block.getOrderByElements()))terms.add(o.getExpression());
        for(var term:terms)if(term instanceof Column col && col.getTable()!=null){
            String owner=col.getTable().getFullyQualifiedName();
            if(owners.contains(owner) && seen.add(owner) && seen.size()>1){
                hit("CLA.006",col,"本查询块的分组或排序键来自不同的表实例。","结合实际计划检查是否需要排序或临时表，不改变业务排序。");
                break;
            }
        }
    }
    private static Expression unwrap(Expression e){
        while(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression inner)e=inner;
        return e;
    }
    private void whereExpression(Expression input){
        var e=unwrap(input);
        if(e==null)return;
        if(e instanceof net.sf.jsqlparser.expression.operators.conditional.AndExpression ||
                e instanceof net.sf.jsqlparser.expression.operators.conditional.OrExpression){
            var b=(BinaryExpression)e;whereExpression(b.getLeftExpression());whereExpression(b.getRightExpression());return;
        }
        if(!fixedSoarReview){LiteralReview.stringPredicate(sql,e,hits);
        ConstantFilter.integerTruth(e).ifPresent(truth->hit(truth?"RES.007":"RES.006",e,
                truth?"这个整数条件恒真。":"这个整数条件恒假。","结论仅针对标出的子表达式；结合外层 AND/OR 审查过滤逻辑。"));}
        if(!fixedSoarReview && e instanceof Between range && !range.isNot()){
            var from=ConstantFilter.integer(range.getBetweenExpressionStart());
            var to=ConstantFilter.integer(range.getBetweenExpressionEnd());
            if(from.isPresent() && to.isPresent() && from.get().compareTo(to.get())>0)
                hit("RES.006",e,"BETWEEN 的整数下界大于上界。","检查边界是否写反，不自动交换。");
        }
        if(e instanceof ComparisonOperator b){
            var left=unwrap(b.getLeftExpression());
            LiteralReview.doubleQuotedExpression(sql,left,hits);
            LiteralReview.doubleQuotedExpression(sql,unwrap(b.getRightExpression()),hits);
            if(left instanceof Column)LiteralReview.precision(sql,unwrap(b.getRightExpression()),hits);
            else if(unwrap(b.getRightExpression()) instanceof Column)LiteralReview.precision(sql,left,hits);
            if(b instanceof EqualsTo && left instanceof EqualsTo)ChainedComparison.inspectWhere(sql,e,hits);
            if(!fixedSoarReview && (left instanceof Function f && f.getParameters()!=null && f.getParameters().stream().anyMatch(Column.class::isInstance)
                    || left instanceof BinaryExpression op && (op instanceof Addition || op instanceof Subtraction || op instanceof Multiplication || op instanceof Division || op instanceof Modulo)
                        && (op.getLeftExpression() instanceof Column || op.getRightExpression() instanceof Column)))
                hit("FUN.001",e,"比较左侧对过滤列进行了函数调用或运算。","结合类型、函数索引和执行计划评估，不断言一定全表扫描。");
        }
    }
    private void blockStyle(PlainSelect block){
        for(var item:block.getSelectItems())
            alias(item.getAlias(),item.getExpression() instanceof net.sf.jsqlparser.schema.Column c?c.getColumnName():null,item);
        var tables=new java.util.HashSet<String>();
        var joins=SelectGuard.list(block.getJoins());
        var schemas=new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        tableStyle(block.getFromItem(),tables,schemas);
        for(var join:joins)tableStyle(join.getRightItem(),tables,schemas);
        boolean usesDefault=schemas.remove("");
        if(!fixedSoarReview && schemas.size()>1)hit("JOI.008",block,"连接表来自多个显式 schema。","核对跨库依赖和部署约定，不将其等同于跨服务器传输。");
        else if(!fixedSoarReview && usesDefault && !schemas.isEmpty() && joins.stream().anyMatch(j->!j.isSimple()))
            hit("JOI.008",block,"连接混用显式和默认 schema；离线无法确认是否跨库。","比较实际连接的默认数据库与显式名称；不要据此推断跨服务器或性能问题。");
        if(block.getDistinct()!=null && (fixedSoarReview?block==root && joins.stream().anyMatch(Join::isSimple):!joins.isEmpty()))
            hit("SUB.003",block,"连接结果需要 DISTINCT。","若只关心另一侧是否存在，可评估 EXISTS；不能在未核实重复语义时直接替换。");
        if(!fixedSoarReview && joins.stream().anyMatch(Join::isSimple) && joins.stream().anyMatch(j->!j.isSimple()))
            hit("JOI.001",block,"同一 FROM 混用了逗号与显式 JOIN。","复核连接优先级和 ON 条件的可见范围。");
        if(!fixedSoarReview && block.getGroupBy()!=null && SelectGuard.list(block.getOrderByElements()).isEmpty())
            hit("CLA.008",block,"分组结果没有显式排序。","只有业务依赖顺序时才添加确定性 ORDER BY。");
    }
    private void tableStyle(FromItem item,java.util.Set<String> tables,java.util.Set<String> schemas){
        if(item instanceof ParenthesedFromItem group){
            // Parenthesized join operands still belong to this block; derived SELECTs do not.
            tableStyle(group.getFromItem(),tables,schemas);
            for(var j:SelectGuard.list(group.getJoins()))tableStyle(j.getRightItem(),tables,schemas);
        }else if(item instanceof Table t){
            schemas.add(t.getSchemaName()==null?"":TableUniqueness.unquote(t.getSchemaName()));
            alias(t.getAlias(),t.getName(),t);
            if(!fixedSoarReview && !tables.add(t.getFullyQualifiedName()))
                hit("JOI.002",t,"查询块多次引用同一表。","自连接可以是有意的；请核对各实例用途，不自动删除连接。");
        }
    }
    private void alias(Alias a,String name,ASTNodeAccess node){
        if(a==null)return;
        if(!a.isUseAs())hit("ALI.001",node,"使用隐式别名。","可用 AS 明确声明别名。");
        if(!fixedSoarReview && a.getName().equals(name))hit("ALI.003",node,"别名与原名称相同。","核对是否需要该别名。");
    }
    private void fixedUnion(SetOperationList set){
        // Vitess nests UNIONs to the left; the final separator is its root operator.
        var ops=set.getOperations();
        if(ops.isEmpty() || ops.stream().anyMatch(op->!(op instanceof UnionOp)) ||
                !(ops.getLast() instanceof UnionOp last) || last.isAll() || last.isDistinct())return;
        var lhs=set.getSelects().get(ops.size()-1).getASTNode();
        if(lhs==null || lhs.jjtGetLastToken()==null)return;
        var token=lhs.jjtGetLastToken().next;
        if(token==null || !token.image.equalsIgnoreCase("UNION"))return;
        int start=token.absoluteBegin-1,end=token.absoluteEnd-1;
        if(start<0 || end>sql.length() || !sql.substring(start,end).equalsIgnoreCase("UNION"))return;
        hits.add(new Finding("SUB.002",Finding.Severity.INFO,"最外层 UNION 请求去重。",
                List.of(Evidence.sql(new Evidence.Span(start,end),"set_operator","UNION","sql")),
                "不能仅因去重有成本就替换为 UNION ALL；先核对重复行是否允许。"));
    }
    @Override public <S> Void visit(SetOperationList set,S context){
        if(!fixedSoarReview && set.getOperations().stream().anyMatch(op->op instanceof UnionOp u && !u.isAll()))
            hit("SUB.002",set,"UNION 需要去重。","只有接受重复行时才考虑 UNION ALL。");
        ordering(set);
        return super.visit(set,context);
    }
    private static boolean literal(Object e){
        return e instanceof LongValue || e instanceof DoubleValue || e instanceof StringValue || e instanceof HexValue;
    }
    private static boolean computedGrouping(Object e){
        while(e instanceof ParenthesedExpressionList<?> g && g.size()==1)e=g.getFirst();
        return computed(e);
    }
    private static boolean computed(Object e){
        return e instanceof Function || e instanceof BinaryExpression || e instanceof CaseExpression || e instanceof CastExpression;
    }
    // A unique output definition is necessary, but GROUP BY also needs proof of no same-named input.
    static SelectItem<?> computedProjection(Select select,Expression e){
        if(!(select instanceof PlainSelect block) || !(e instanceof Column c) || c.getTable()!=null)return null;
        SelectItem<?> found=null;
        for(var item:block.getSelectItems()){
            var expr=item.getExpression();
            if(expr instanceof AllColumns)return null; // unknown output names
            String name=item.getAlias()!=null?item.getAlias().getName():expr instanceof Column col?col.getColumnName():null;
            if(c.getColumnName().equalsIgnoreCase(name)){
                if(found!=null || !computed(expr))return null;
                found=item;
            }
        }
        return found;
    }
    private void ordering(Select select){
        if(!fixedSoarReview && select.getLimit()!=null){
            var offset=select.getOffset()!=null?select.getOffset().getOffset():select.getLimit().getOffset();
            if(ConstantFilter.integer(offset).filter(n->n.bitLength()<=63 && n.longValue()>1000).isPresent())
                hit("CLA.003",offset,"分页偏移超过静态规则的 1000 行阈值。","核对扫描代价；若需要随机跳页，不直接改成游标分页。");
        }
        Boolean firstAscending=null;
        boolean reported=false;
        for(var o:SelectGuard.list(select.getOrderByElements())){
            boolean ascending=!o.isAscDescPresent() || o.isAsc();
            if(firstAscending==null)firstAscending=ascending;
            else if(!reported && firstAscending!=ascending){
                if(!fixedSoarReview)hit("CLA.007",o.getExpression(),"同一排序混用升序和降序。","检查索引各列的排序方向和执行计划，不改变业务排序。");
                if(!fixedSoarReview)hit("KEY.008",o.getExpression(),"混合排序方向需要匹配的索引方向。",
                        "MySQL 8.0 可使用降序索引。核对各列方向和执行计划，不据此断定索引失效。");
                reported=true;
            }
            var e=o.getExpression();
            if(!fixedSoarReview && (computed(e) || computedProjection(select,e)!=null))hit("CLA.009",e,"按计算表达式排序。","结合执行计划检查排序开销；不要假定一定发生 filesort。");
            if(!fixedSoarReview && literal(e))hit("CLA.005",e,"ORDER BY 使用字面量或投影序号。","区分常量与位置引用，避免投影变化导致排序改变。");
            if(!fixedSoarReview && e instanceof Function f && "rand".equalsIgnoreCase(f.getName()))
                hit("CLA.002",e,"按随机值排序。","检查参与随机排序的行数；替代采样方式需满足业务分布要求。");
        }
    }
    private static final java.util.regex.Pattern DISTINCT_WORD=java.util.regex.Pattern.compile("(?i)(?<![a-z0-9_])distinct(?![a-z0-9_])");
    private void fixedDistinctWords(){
        var block=root.getASTNode();
        if(block==null)return;
        int count=0,max=limits.get(ReviewLimits.Limit.DISTINCT_USES);
        // The fixed CLI drops comments before the callback, but keeps quoted text.
        var match=DISTINCT_WORD.matcher(sql).useTransparentBounds(true);
        for(var token=block.jjtGetFirstToken();token!=null && token.kind!=0;token=token.next){
            int a=token.absoluteBegin-1,b=token.absoluteEnd-1;
            if(a>=0 && b>=a && b<=sql.length()){
                match.region(a,b);
                while(match.find())if(++count>max){
                    hits.add(new Finding("DIS.001",Finding.Severity.INFO,"SQL 文本中的 DISTINCT 词数超过 "+max+"。",
                            List.of(Evidence.sql(new Evidence.Span(match.start(),match.end()),"distinct_words",count,"sql")),
                            "固定版也计入引号中的文字；不能仅凭词数判断实际去重次数。"));
                    return;
                }
            }
            if(token==block.jjtGetLastToken())break;
        }
    }
    private void distinct(ASTNodeAccess node){
        if(fixedSoarReview)return;
        int max=limits.get(ReviewLimits.Limit.DISTINCT_USES);
        if(distinctCount++==max)hit("DIS.001",node,"整条语句的投影和函数累计使用 DISTINCT 超过 "+max+" 次。","检查各处是否有独立去重需求，不自动移除。");
    }
    @Override public <S> Void visit(net.sf.jsqlparser.expression.operators.conditional.OrExpression or,S context){
        reportOr(or);
        return super.visit(or,context);
    }
    @Override public <S> Void visit(Concat pipes,S context){
        if(fixedSoarReview&&reviewOr){
            hit("ARG.008",pipes,"固定版 Vitess 将双竖线解析为 OR。","目标会话可能启用 PIPES_AS_CONCAT，未验证 SQL 模式，不自动改写。");
            reviewOr=false;
        }
        return super.visit(pipes,context);
    }
    private void reportOr(net.sf.jsqlparser.expression.operators.conditional.OrExpression or){
        if(reviewOr){
            hit("ARG.008",or,"SELECT 含 OR 逻辑分支。","逐个核对分支的列和类型；不同列不能直接合并为 IN，OR 本身不代表索引失效。");
            reviewOr=false; // upstream heuristic emits one finding per SELECT statement
        }
    }
    @Override public <S> Void visit(NotEqualsTo e,S context){
        if("!=".equals(e.getStringExpression()))hit("STA.001",e,"使用非标准不等运算符 !=。","如需跨库移植可使用 <>；不是性能问题。");
        return super.visit(e,context);
    }
    @Override public <S> Void visit(Function f,S context){
        if(f.isDistinct())distinct(f);
        if(fixedSoarReview && f.getParameters()!=null && f.getParameters().stream().anyMatch(AllColumns.class::isInstance)){
            // Vitess sees a wildcard argument; its COL.001 callback exempts ordinary COUNT(*).
            boolean plainCount="count".equalsIgnoreCase(f.getName()) && !f.isDistinct() && !f.isAllColumns()
                    && f.getParameters().size()==1 && !(f.getParameters().getFirst() instanceof AllTableColumns);
            if(!plainCount){
                if(!f.isAllColumns())hit("COL.001",f,"固定规则在函数参数中发现通配符。","这不是可直接展开为列清单的投影。");
                var span=OfflineInput.fragment(sql,f);
                hits.add(new Finding("ERR.000",Finding.Severity.INFO,"固定版内置解析器不接受此通配符参数。",
                        List.of(Evidence.sql(span.span(),"fixed_select_syntax_FUNCTION_STAR_ARGUMENT",true,"sql")),
                        "这是固定解析器的诊断，不是服务器报错。"));
            }
        }
        if(!fixedSoarReview && "sysdate".equalsIgnoreCase(f.getName()))
            hit("FUN.004",f,"使用 SYSDATE 获取执行时刻。","核对时间语义，不直接替换为语句开始时刻。");
        if("count".equalsIgnoreCase(f.getName()) && !f.isDistinct() && f.getParameters()!=null && f.getParameters().size()==1
                && (literal(f.getParameters().getFirst()) || f.getParameters().getFirst() instanceof net.sf.jsqlparser.schema.Column))
            hit("FUN.005",f,"COUNT 统计表达式的非 NULL 值。","仅在确认表达式非空且业务要计行数时考虑 COUNT(*)。");
        if(!fixedSoarReview && "count".equalsIgnoreCase(f.getName()) && f.isDistinct() && f.getParameters()!=null && f.getParameters().size()>1)
            hit("DIS.002",f,"对多个表达式的组合计算去重计数。","评估组合基数、NULL 和索引，不能简单拆为多个 COUNT。");
        return super.visit(f,context);
    }
    @Override public <S> Void visit(InExpression in,S context){
        if(!fixedSoarReview && in.isNot())negative(in);
        if(!in.isNot() && in.getRightExpression() instanceof ParenthesedSelect sub && sub.getSelect().getLimit()!=null)
            hit("SUB.005",in,"IN 子查询直接使用 LIMIT。","核对目标 MySQL 版本对此语法的支持和所需的行选择顺序。");
        return super.visit(in,context);
    }
    @Override public <S> Void visit(IsNullExpression e,S context){
        hit("ARG.006",e,"显式判断 NULL。","根据数据分布和计划判断是否需要调整，不把 NULL 替换成哨兵值。");
        return super.visit(e,context);
    }
    @Override public <S> Void visit(StringValue v,S context){
        if(v.getValue().startsWith(" ") || v.getValue().endsWith(" "))
            hit("ARG.009",v,"字符串字面量首尾含空格。","核对实际数据与排序规则，不自动 trim。");
        return super.visit(v,context);
    }
    @Override public <S> Void visit(LikeExpression like,S context){
        if(!fixedSoarReview && like.isNot())negative(like);
        if(like.getLikeKeyWord()!=LikeExpression.KeyWord.LIKE){
            if(like.getLikeKeyWord()==LikeExpression.KeyWord.REGEXP || like.getLikeKeyWord()==LikeExpression.KeyWord.RLIKE ||
                    like.getLikeKeyWord()==LikeExpression.KeyWord.SIMILAR_TO)
                hit("ARG.007",like,"使用正则模式匹配。","核对输入规模和匹配语义，不直接改成等号或 LIKE。");
            return super.visit(like,context);
        }
        if(fixedSoarReview)return super.visit(like,context); // shared original-tree walk also covers DML and ORDER BY
        if(!like.isNot() && (like.getRightExpression() instanceof LongValue || like.getRightExpression() instanceof DoubleValue))
            hit("ARG.002",like,"LIKE 使用不含通配符的数字字面量。","先核对字符串转换及排序规则；不直接改写为数值等号。");
        if(like.getRightExpression() instanceof StringValue pattern && !pattern.getValue().contains("\\")){
            String esc=like.getEscape()==null?"":like.getEscape() instanceof StringValue v?v.getValue():null;
            if(esc!=null && esc.length()<=1 && !esc.equals("\\"))pattern(like,pattern.getValue(),esc);
        }
        return super.visit(like,context);
    }
    private void negative(ASTNodeAccess e){
        hit("ARG.011",e,"使用否定匹配条件。","结合 NULL 语义、选择性及实际计划评估，不机械反转条件。");
    }
    private void pattern(LikeExpression like,String value,String escape){
        boolean wild=false;
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(!escape.isEmpty() && c==escape.charAt(0)){
                if(++i==value.length())return;
            }else if(c=='%' || c=='_'){
                wild=true;
                if(i==0)hit("ARG.001",like,"模式以通配符开头。","仅当搜索需求允许时考虑前缀搜索。");
            }
        }
        if(!wild)hit("ARG.002",like,"LIKE 字面模式无未转义的通配符。","评估精确匹配；先核对转义、尾随空格和排序规则。");
    }
    private void hit(String code,ASTNodeAccess node,String message,String recommendation){
        hits.add(new Finding(code,Finding.Severity.INFO,message,List.of(OfflineInput.fragment(sql,node)),recommendation));
    }
}
