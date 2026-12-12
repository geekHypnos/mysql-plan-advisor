package advisor.core;

import static advisor.core.ReviewLimits.Limit.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.sf.jsqlparser.statement.alter.Alter;
import net.sf.jsqlparser.statement.alter.AlterOperation;
import net.sf.jsqlparser.statement.alter.AlterExpression.ConvertType;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.create.table.ColumnDefinition;
import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.upsert.Upsert;
import net.sf.jsqlparser.statement.upsert.UpsertType;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.statement.truncate.Truncate;
import net.sf.jsqlparser.statement.update.Update;

/** No connection, statement execution, simulation, or automatic rewrite. */
final class MutationReview {
    private static final java.util.regex.Pattern DROP_DATABASE=java.util.regex.Pattern.compile(
            "(?i)\\s*DROP\\s+DATABASE\\s+(?:IF\\s+EXISTS\\s+)?([\\p{L}_][\\p{L}\\p{N}_]*|`(?:[^`\\r\\n]|``)+`)\\s*;?\\s*");
    // These single-target forms are audit-only. Never substitute the index name for its owner.
    private static final String IDENT="(?:[a-z_][a-z_0-9$]*|`(?:[^`\\r\\n]|``)+`)";
    private static final java.util.regex.Pattern ADMIN_TARGET=java.util.regex.Pattern.compile(
            "(?i)\\s*(?:ANALYZE\\s+TABLE|DROP\\s+INDEX\\s+"+IDENT+"\\s+ON)\\s+(?:"+IDENT+"\\s*\\.\\s*)?("+IDENT+")\\s*;?\\s*");
    private final String sql;
    private final List<Finding> findings=new ArrayList<>();
    private final DdlReviewPolicy policy;
    private final DdlCharacterPolicy characters;
    private final ReviewLimits limits;
    private final boolean fixedSoarReview;
    MutationReview(String sql,DdlReviewPolicy policy,ReviewLimits limits,boolean fixedSoarReview){
        this.fixedSoarReview=fixedSoarReview;
        this.sql=sql;this.policy=policy;this.characters=new DdlCharacterPolicy(policy);this.limits=limits;
    }
    List<Finding> inspect(){
        // JSqlParser does not accept MySQL DROP DATABASE. For this audit-only
        // form identify the whole statement, including its single target.
        if(sql!=null && !sql.isBlank()){
            var owner=ADMIN_TARGET.matcher(sql);
            if(owner.matches()){
                if(unquote(owner.group(1)).equalsIgnoreCase("dual")){
                    var loc=Evidence.sql(new Evidence.Span(owner.start(1),owner.end(1)),"fragment",owner.group(1),"sql");
                    findings.add(new Finding("TBL.003",Finding.Severity.INFO,"目标表与 DUAL 同名。",List.of(loc),
                            "核对是否有意操作同名业务表；本检查不执行维护语句。"));
                }
                if(sql.stripLeading().regionMatches(true,0,"ANALYZE",0,7))return finish();
                // DROP keeps the existing object-removal diagnostic from the parsed statement below.
            }
            if(characters.database(sql,findings))return finish();
            var load=FileTransferReview.load(sql);
            if(load!=null)return List.of(load);
            var stored=StoredObjectReview.inspect(sql);
            if(stored!=null)return List.of(stored);
            var dropDb=DROP_DATABASE.matcher(sql);
            if(dropDb.matches()){
                var span=new Evidence.Span(dropDb.start(1),dropDb.end(1));
                findings.add(new Finding("SEC.003",Finding.Severity.WARNING,"该语句删除整个数据库。",
                        List.of(Evidence.sql(span,"fragment",dropDb.group(1),"sql")),"核对目标库、备份和恢复路径；本审查不执行删除。"));
                return finish();
            }
        }
        net.sf.jsqlparser.statement.Statement statement;
        boolean rangeCreate=false;
        try{statement=fixedSoarReview?FixedPredicateCallback.parseForReview(sql,OfflineInput::fixedMutation):OfflineInput.mutation(sql);}
        catch(IllegalArgumentException original){
            if(!(original.getCause() instanceof net.sf.jsqlparser.JSQLParserException))throw original;
            // Only retry a rejected form. The normalized read side has the same offsets,
            // so the ordinary DELETE callbacks report evidence against the caller's source.
            String alternate=fixedSoarReview?JoinedWritePreview.normalizeUsingDelete(sql):sql;
            if(!alternate.equals(sql)){
                statement=FixedPredicateCallback.parseForReview(alternate,OfflineInput::mutation);
            }else{
                statement=PartitionDefinition.parseRangeCreate(sql,original);
                rangeCreate=true;
            }
        }
        switch(statement){
            case net.sf.jsqlparser.statement.SetStatement set when fixedSoarReview && sql.contains("sysdate") -> {
                FixedSysdate.inspectAssignments(set,sql,findings);
                if(findings.isEmpty())throw new IllegalArgumentException("Unsupported SET review shape");
            }
            case Update u -> {
                ChainedComparison.inspectWhere(sql,u.getWhere(),findings);
                QueryExpressionReview.inspect(sql,statement,u.getTable(),findings,limits,fixedSoarReview);
                if(!SelectGuard.list(u.getStartJoins()).isEmpty() || !SelectGuard.list(u.getJoins()).isEmpty())joinedWrite(u.getTable());
                if(fixedSoarReview)fixedSetAnd(u.getTable());
                else for(var set:u.getUpdateSets())for(var value:set.getValues()){
                    while(value instanceof ParenthesedExpressionList<?> group && group.size()==1)value=group.getFirst();
                    if(value instanceof net.sf.jsqlparser.expression.operators.conditional.AndExpression)
                        add("RES.005",u.getTable(),"SET 赋值右侧包含 AND，结果是逻辑值。","确认是否误用 AND 代替多个赋值之间的逗号；不自动替换。");
                }
                if(u.getWhere()==null)add("CLA.015",u.getTable(),"UPDATE 未指定 WHERE。","确认预期的更新范围和目标行数。");
                if(u.getLimit()!=null)add("RES.003",u.getLimit().getRowCount(),"UPDATE 使用 LIMIT。","确认分批更新的顺序、范围和重试语义。");
                if(!SelectGuard.list(u.getOrderByElements()).isEmpty())add("RES.004",u.getOrderByElements().getFirst().getExpression(),"UPDATE 按指定顺序处理。","检查顺序是否用于保证约束或选择批次，不机械删除。");
            }
            case Delete d -> {
                ChainedComparison.inspectWhere(sql,d.getWhere(),findings);
                QueryExpressionReview.inspect(sql,statement,d.getTable(),findings,limits,fixedSoarReview);
                destructive(d.getTable());
                if(!SelectGuard.list(d.getJoins()).isEmpty() || SelectGuard.list(d.getUsingList()).size()>1)joinedWrite(d.getTable());
                if(d.getWhere()==null)add("CLA.014",d.getTable(),"DELETE 未指定 WHERE。","确认影响范围；TRUNCATE 与 DELETE 的语义不同。");
            }
            case Insert i -> {
                QueryExpressionReview.inspect(sql,statement,i.getTable(),findings,limits,fixedSoarReview);
                insertSource(i.getTable(),i.getSelect(),!SelectGuard.list(i.getColumns()).isEmpty(),!SelectGuard.list(i.getSetUpdateSets()).isEmpty());
                if(fixedSoarReview && !SelectGuard.list(i.getDuplicateUpdateSets()).isEmpty())fixedDuplicate(i.getTable(),false);
                else if(!SelectGuard.list(i.getDuplicateUpdateSets()).isEmpty())
                    add("LCK.002",i.getTable(),"INSERT 包含重复键更新。","核对唯一键冲突、更新语义与并发争用。");
            }
            case Upsert u when u.getUpsertType()==UpsertType.REPLACE || u.getUpsertType()==UpsertType.REPLACE_SET -> {
                QueryExpressionReview.inspect(sql,statement,u.getTable(),findings,limits,fixedSoarReview);
                if(fixedSoarReview && !SelectGuard.list(u.getDuplicateUpdateSets()).isEmpty())fixedDuplicate(u.getTable(),true);
                insertSource(u.getTable(),u.getSelect(),!SelectGuard.list(u.getColumns()).isEmpty(),u.getUpsertType()==UpsertType.REPLACE_SET || !SelectGuard.list(u.getUpdateSets()).isEmpty());
            }
            case net.sf.jsqlparser.statement.create.view.AlterView v -> tableName(v.getView());
            case net.sf.jsqlparser.statement.create.view.CreateView v -> {
                QueryExpressionReview.inspect(sql,statement,v.getView(),findings,limits,fixedSoarReview);
                add("TBL.006",v.getView(),"创建或替换视图。","检查视图依赖和底层查询计划；视图本身不等于慢查询。");
            }
            case net.sf.jsqlparser.statement.create.index.CreateIndex ci -> index(OfflineInput.fragment(sql,ci.getTable()),ci.getIndex(),true);
            case CreateTable t -> {
                if(rangeCreate || PartitionDefinition.hasNativeOption(t))partition(t.getTable());
                QueryExpressionReview.inspect(sql,statement,t.getTable(),findings,limits,fixedSoarReview);
                tableName(t.getTable());
                var owner=OfflineInput.fragment(sql,t.getTable());
                schemaName(owner,t.getTable().getName());
                boolean partial=fixedSoarReview&&knownPartialTableSpec(t);
                tableOptions(t,partial);
                var parts=DdlLocations.create(t);
                primaryKeyPolicy(t,partial,parts);
                var indexes=SelectGuard.list(t.getIndexes());
                if(indexes.size()>limits.get(TABLE_KEYS))
                    add("KEY.005",t.getTable(),"表级索引和约束定义超过 "+limits.get(TABLE_KEYS)+" 项，不等同于物理索引数量。","结合写入开销、覆盖情况和实际访问路径审查，不自动删除。");
                for(int i=0;i<indexes.size();i++){
                    var at=parts.isEmpty()?owner:parts.get(parts.size()-indexes.size()+i).definition(sql,owner);
                    index(at,indexes.get(i),false);
                }
                if(SelectGuard.list(t.getCreateOptionsStrings()).stream().anyMatch("TEMPORARY"::equalsIgnoreCase))
                    add("TBL.007",t.getTable(),"创建会话级临时表。","确认连接生命周期及同名表遮蔽。");
                var columns=SelectGuard.list(t.getColumnDefinitions());
                long lobs=columns.stream().filter(col->col.getColDataType()!=null && col.getColDataType().getDataType()!=null
                        && isLob(col.getColDataType().getDataType())).count();
                if(lobs>limits.get(LOB_COLUMNS))add("COL.007",t.getTable(),"表定义包含 "+lobs+" 个 TEXT/BLOB 列。","检查常用投影与实际读取量，不仅按列数拆表。");
                if(columns.size()>limits.get(TABLE_COLUMNS))
                    add("COL.006",t.getTable(),"表定义含 "+columns.size()+" 列。","结合访问模式审查行宽，不能只按列数决定拆表。");
                columns(t.getTable(),columns,parts,true);
            }
            case Alter a -> {
                QueryExpressionReview.inspect(sql,statement,a.getTable(),findings,limits,fixedSoarReview);
                tableName(a.getTable());
                if(a.getAlterExpressions().stream().anyMatch(e->!SelectGuard.list(e.getPartitionDefinitions()).isEmpty()))
                    partition(a.getTable());
                var nextClause=a.getTable().getASTNode().jjtGetLastToken().next;
                for(var e:a.getAlterExpressions()){
                    var clause=nextClause;
                    nextClause=AlterReviewSyntax.afterClause(clause);
                    var charsetAlias=AlterReviewSyntax.charsetOptions(e);
                    if(e.getOperation()==AlterOperation.CONVERT && e.getConvertType()==ConvertType.CONVERT_TO)
                        add("ALT.001",a.getTable(),"CONVERT TO 会转换已有字符列，并改变表默认字符集。","评估数据能否无损转换，以及排序、唯一键和表重建的影响。");
                    else if((e.getOperation()==AlterOperation.CONVERT && e.getCharacterSet()!=null)
                            || e.getOperation()==AlterOperation.COLLATE || charsetAlias!=null)
                        add("ALT.001",a.getTable(),"此子句设置表默认字符集或排序规则，不会转换已有字符列。","如果目标是迁移已有数据，请单独评估列类型、编码与排序规则；不自动改写 DDL。");
                    if(e.getOperation()==AlterOperation.ENGINE && e.getEngineOption()!=null && disallowedEngine(e.getEngineOption()))
                        add("TBL.002",a.getTable(),"指定的新表引擎 "+e.getEngineOption()+" 未列在许可清单。","核对事务、约束和迁移成本，不自动转换引擎。");
                    if(e.getOperation()==AlterOperation.CONVERT || e.getOperation()==AlterOperation.COLLATE){
                        alterCharacterOption(a,clause,"CHARSET",e.getCharacterSet());
                        alterCharacterOption(a,clause,"COLLATE",e.getCollation());
                    }
                    if(charsetAlias!=null){
                        alterCharacterOption(a,clause,"CHARSET",charsetAlias.group(1));
                        alterCharacterOption(a,clause,"COLLATE",charsetAlias.group(2));
                    }
                    var parts=DdlLocations.alter(clause,nextClause,e.getOperation());
                    var owner=OfflineInput.fragment(sql,a.getTable());
                    var at=parts.size()==1?parts.getFirst().definition(sql,owner):owner;
                    if(e.getOperation()==AlterOperation.ADD){
                        if(e.getIndex()!=null)index(at,e.getIndex(),true);
                        else if(!SelectGuard.list(e.getPkColumns()).isEmpty() || !SelectGuard.list(e.getUkColumns()).isEmpty()){
                            keyParts(at,!SelectGuard.list(e.getPkColumns()).isEmpty()?e.getPkColumns():e.getUkColumns());
                            newUniqueKey(at);
                            if(!SelectGuard.list(e.getUkColumns()).isEmpty())indexName(at,e.getUkName(),true);
                        }else if(!SelectGuard.list(e.getFkColumns()).isEmpty()){
                            keyParts(at,e.getFkColumns());
                            referencedParts(at,e.getFkColumns(),e.getFkSourceColumns());
                            foreignKey(at);
                        }
                    }
                    columns(a.getTable(),SelectGuard.list(e.getColDataTypeList()),parts,
                            Set.of(AlterOperation.ADD,AlterOperation.MODIFY,AlterOperation.CHANGE).contains(e.getOperation()));
                    if(e.getOperation()==AlterOperation.DROP && e.getColumnName()!=null)
                        add("ALT.003",at,"删除列 "+e.getColumnName()+"。","检查读取、写入及索引依赖。");
                    if(e.getOperation()==AlterOperation.DROP_PRIMARY_KEY || e.getOperation()==AlterOperation.DROP && e.getIndex()!=null)
                        add("ALT.004",at,"删除键或索引。","核对唯一性约束、外键及访问路径。");
                }
            }
            case net.sf.jsqlparser.statement.drop.Drop d -> destructive(d.getName());
            case Truncate t -> {
                add("SEC.001",t.getTable(),"TRUNCATE 清空目标表。","核对数据保留要求和隐式提交影响。");
                destructive(t.getTable());
            }
            default -> {
                // The parser does not classify standalone CREATE FULLTEXT INDEX.
                // Recognize only that leading modifier, then validate as an ordinary
                // CREATE INDEX. Blanking it preserves the target's original offsets.
                var modifier=java.util.regex.Pattern.compile("(?i)^\\s*CREATE\\s+(FULLTEXT)\\s+(?=INDEX\\s)").matcher(sql);
                if(!modifier.find() || !(OfflineInput.single(sql.substring(0,modifier.start(1))+" ".repeat(8)+
                        sql.substring(modifier.end(1))) instanceof net.sf.jsqlparser.statement.create.index.CreateIndex ci))
                    throw new IllegalArgumentException("Unsupported statement for offline mutation/DDL review");
                keyParts(OfflineInput.fragment(sql,ci.getTable()),SelectGuard.list(ci.getIndex().getColumnsNames()));
                add("KEY.010",ci.getTable(),"定义了全文索引。","确认分词、查询语言与维护开销符合检索需求。");
            }
        }
        return finish();
    }
    private List<Finding> finish(){
        SourceTokenReview.inspect(sql,findings);
        return List.copyOf(findings);
    }
    private void partition(Table target){
        add("TBL.001",target,"语句声明了分区布局或分区定义。","用典型谓词和执行计划核对分区裁剪，并评估维护成本；不自动移除分区。");
    }
    private void destructive(Table target){
        add("SEC.003",target,"该语句会删除数据或数据库对象。","执行前确认目标范围、恢复路径及所需备份；本审查不执行语句。");
    }
    // The pinned callback searches the formatted assignment list, not the
    // entire UPDATE and not just a boolean expression at the root of each RHS.
    private void fixedSetAnd(Table anchor){
        var root=anchor.getASTNode();
        if(root==null)return;
        while(root.jjtGetParent() instanceof net.sf.jsqlparser.parser.SimpleNode parent)root=parent;
        int depth=0;
        boolean assignments=false;
        for(var t=root.jjtGetFirstToken();t!=null && t.kind!=0;t=t.next){
            var word=t.image;
            if(word.equals("(")){depth++;continue;}
            if(word.equals(")")){depth--;continue;}
            if(!assignments){
                if(depth==0 && word.equalsIgnoreCase("SET"))assignments=true;
                continue;
            }
            if(depth==0 && (word.equalsIgnoreCase("WHERE") || word.equalsIgnoreCase("ORDER") || word.equalsIgnoreCase("LIMIT")))return;
            boolean hit=word.equalsIgnoreCase("AND") || word.equals("&&");
            if(!hit){
                var literal=FixedVitessWords.stringValue(word);
                hit=literal!=null?literal.contains(" and "):word.startsWith("`") && word.contains(" and ");
            }
            if(hit){
                var span=new Evidence.Span(t.absoluteBegin-1,t.absoluteEnd-1);
                findings.add(new Finding("RES.005",Finding.Severity.WARNING,"UPDATE 赋值列表的格式化文本中出现了 and。",
                        List.of(Evidence.sql(span,"assignment_and",true,"sql")),
                        "检查是否把赋值分隔逗号写成 AND；条件表达式、BETWEEN 和引号内文字也可能命中，不自动替换。"));
                return;
            }
        }
    }
    private void joinedWrite(Table target){
        if(!fixedSoarReview)add("JOI.007",target,"写操作使用多个连接表。","核对每个目标行的匹配数、影响范围与锁定顺序。");
    }
    // Vitess keeps the CREATE target but returns a nil TableSpec on unsupported column/index grammar.
    // Independent callbacks reading raw SQL or TiDB's AST must remain active.
    private static boolean knownPartialTableSpec(CreateTable t){
        for(var c:SelectGuard.list(t.getColumnDefinitions())){
            if(FixedVitessWords.keyword(c.getColumnName()))return true; // column_definition requires ID
            var type=c.getColDataType();if(type!=null&&Set.of("BOOL","BOOLEAN").contains(type.getDataType().toUpperCase(Locale.ROOT)))return true;
        }
        for(var idx:SelectGuard.list(t.getIndexes()))if(idx.getType()!=null&&idx.getType().toUpperCase(Locale.ROOT).startsWith("FULLTEXT"))return true;
        return false;
    }
    private void primaryKeyPolicy(CreateTable t,boolean partial,List<DdlLocations.Part> parts){
        var columns=SelectGuard.list(t.getColumnDefinitions());
        if(sql.contains("/*!") || sql.contains("/*+"))return;
        if(t.getLikeTable()!=null){
            add("CHECK_INHERITED_ROW_KEY",t.getLikeTable(),"LIKE 从源表复制定义，语句未展示源表键。",
                    "核对源表定义中是否有可用于在线变更的主键或唯一键；不能仅凭 LIKE 断言缺键。");
            return;
        }
        if(t.getSelect()!=null){
            if(columns.isEmpty() && SelectGuard.list(t.getIndexes()).isEmpty())
                add("CHECK_CTAS_ROW_KEY",t.getTable(),"查询投影不等同于目标键定义。",
                        "核对新表是否具有所需行标识；不要假定 SELECT 会复制源表主键。");
            return;
        }
        if(columns.isEmpty())return;
        var primary=new ArrayList<String>();
        boolean unique=false;
        for(var k:SelectGuard.list(t.getIndexes())){
            String kind=k.getType()==null?"":k.getType().toUpperCase(Locale.ROOT);
            if(kind.equals("PRIMARY KEY")){
                var names=SelectGuard.list(k.getColumnsNames());
                if(names.isEmpty())return;
                primary.addAll(names);
            }
            unique|=kind.startsWith("UNIQUE");
        }
        for(var col:columns){
            var specs=SelectGuard.list(col.getColumnSpecs()).stream().map(v->v.toUpperCase(Locale.ROOT)).toList();
            if(java.util.Collections.indexOfSubList(specs,List.of("PRIMARY","KEY"))>=0){
                if(!fixedSoarReview)primary.add(col.getColumnName());
                unique=true; // inline PRIMARY also satisfies the independent row-key check
            }
            unique|=specs.contains("UNIQUE");
        }
        if(primary.isEmpty() && !unique)
            add("KEY.002",t.getTable(),"表定义中未声明主键或唯一键。","评估在线变更工具的行标识要求；不能只凭 DDL 断定所有在线变更均不可用。");
        if(partial)return;
        if(primary.size()!=1){
            add("KEY.007",t.getTable(),fixedSoarReview?"固定版回调未找到表级的单列 PRIMARY KEY；不代表 MySQL 没有主键。":primary.isEmpty()?"表定义未声明主键。":"声明了复合主键，不是单列整数主键。","根据业务标识和访问路径评估，不自动替换主键。");
            return;
        }
        for(int i=0;i<columns.size();i++){
            var col=columns.get(i);
            var column=unquote(col.getColumnName());var key=unquote(primary.getFirst());
            if(!(fixedSoarReview?column.equals(key):column.equalsIgnoreCase(key)))continue;
            if(col.getColDataType()==null || col.getColDataType().getDataType()==null)return;
            String type=col.getColDataType().getDataType().toUpperCase(Locale.ROOT);
            var specs=SelectGuard.list(col.getColumnSpecs()).stream().map(v->v.toUpperCase(Locale.ROOT)).toList();
            boolean intKey=type.matches("(INT|INTEGER|BIGINT)(\\s*\\([0-9]+\\))?( UNSIGNED)?");
            // The registered RulePKNotInt returns one code. A missing AUTO_INCREMENT
            // overwrites its preceding signedness warning, even if KEY.001 is ignored later.
            var owner=OfflineInput.fragment(sql,t.getTable());
            var at=parts.isEmpty()?owner:parts.get(i).column(sql,col.getColumnName(),owner);
            boolean noAuto=intKey&&!specs.contains("AUTO_INCREMENT");
            if((!fixedSoarReview||!noAuto)&&(!intKey || !(specs.contains("UNSIGNED") || type.endsWith(" UNSIGNED"))))
                add("KEY.007",at,"主键 "+col.getColumnName()+" 不符合无符号 INT/BIGINT 约定。","核对值域、外键和客户端类型；该约定并非唯一合理设计。");
            if(noAuto)
                add("KEY.001",at,"整数主键 "+col.getColumnName()+" 未声明 AUTO_INCREMENT。","确认是否由应用或外部系统分配 ID，不自动改变分配方式。");
            return;
        }
    }
    private static String unquote(String name){
        return name.length()>1 && name.startsWith("`") && name.endsWith("`")?name.substring(1,name.length()-1).replace("``","`"):name;
    }
    private void keyParts(Evidence at,List<String> parts){
        if(parts.size()>1)add("KEY.004",at,"同一个索引或键定义包含多个键部分："+String.join(", ",parts)+"。",
                "核对所声明的键顺序与访问模式及约束用途；结合索引类型和实际查询验证，不自动重排。");
        if(parts.size()>limits.get(KEY_PARTS))add("KEY.006",at,"索引或约束的键列超过 "+limits.get(KEY_PARTS)+" 个。","核对联合键顺序、宽度与实际访问模式，不直接截断键列。");
    }
    private void referencedParts(Evidence at,List<String> local,List<String> referenced){
        int max=limits.get(KEY_PARTS);
        // If both exceed the limit the local definition already reported KEY.006.
        if(SelectGuard.list(local).size()<=max && SelectGuard.list(referenced).size()>max)
            add("KEY.006",at,"外键的 REFERENCES 列表超过 "+max+" 列。","核对两端列数、顺序和约束定义；不截断引用列。");
    }
    private void foreignKey(Evidence at){
        add("KEY.003",at,"定义了外键依赖。","核对约束检查、级联行为和发布顺序，不自动移除参照完整性约束。");
    }
    private void newUniqueKey(Evidence at){
        add("KEY.009",at,"在已有表上新增唯一性约束。","先按键列及其 NULL 语义核查存量重复值；本工具不扫描业务数据。");
    }
    private void index(Evidence at,net.sf.jsqlparser.statement.create.table.Index idx,boolean existingTable){
        String raw=idx.getType()!=null?idx.getType():idx.getIndexKeyword();
        String kind=raw==null?"":raw.strip().toUpperCase(Locale.ROOT);
        if(kind.equals("FOREIGN KEY")){
            foreignKey(at);
            if(idx instanceof net.sf.jsqlparser.statement.create.table.ForeignKeyIndex fk)
                referencedParts(at,idx.getColumns()==null?List.of():idx.getColumnsNames(),fk.getReferencedColumnNames());
        }
        // CHECK is also represented as an Index but has an expression instead of key parts.
        if(idx.getColumns()!=null)keyParts(at,idx.getColumnsNames());
        if(kind.startsWith("FULLTEXT"))add("KEY.010",at,"定义了全文索引。","确认分词、查询语言与维护开销符合检索需求。");
        boolean unique=kind.startsWith("UNIQUE");
        if(existingTable && (unique || kind.equals("PRIMARY KEY")))newUniqueKey(at);
        if(unique || kind.equals("KEY") || kind.equals("INDEX"))indexName(at,idx.getName(),unique);
    }
    private void indexName(Evidence at,String name,boolean unique){
        String prefix=unique?policy.uniqueIndexPrefix():policy.indexPrefix();
        if(name==null || name.isEmpty()){
            if(!prefix.isEmpty())add("STA.003",at,"索引未显式命名，未声明 "+prefix+" 前缀。","核对团队命名约定；不推断服务器最终分配的名称。");
            return;
        }
        name=unquote(name);
        if(!name.startsWith(prefix))add("STA.003",at,"索引 "+name+" 未使用 "+prefix+" 前缀。","核对团队命名约定；不代表性能问题。");
    }
    private void schemaName(Evidence at,String raw){
        String name=unquote(raw);
        if(SchemaNames.keyword(name))findings.add(new Finding("KWR.002",Finding.Severity.INFO,
                raw+" 与对标版本词表中的关键字同名。",List.of(at),
                "按目标 MySQL 版本核对保留字和引用要求；离线词表不证明名称非法。"));
        if(SchemaNames.plural(name))findings.add(new Finding("KWR.003",Finding.Severity.INFO,
                raw+" 按对标词形规则可单数化（缩写也可能命中）。",List.of(at),
                "按团队约定决定是否保留；不自动改名，也不视作性能缺陷。"));
    }
    private void tableName(Table table){
        if(Set.of("dual","`dual`").contains(table.getName().toLowerCase(Locale.ROOT)))
            add("TBL.003",table,"表名与 DUAL 相同。","使用能明确表达业务含义的名称。");
    }
    private void alterCharacterOption(Alter a,net.sf.jsqlparser.parser.Token clause,String kind,String value){
        if(value==null)return;
        var evidence=AlterReviewSyntax.optionValue(sql,clause,kind,value);
        characters.check(kind,value,evidence==null?OfflineInput.fragment(sql,a.getTable()):evidence,"",findings);
    }
    private boolean disallowedEngine(String engine){
        return engine==null || !policy.allowedEngines().isEmpty() && !policy.allowedEngines().contains(engine.toLowerCase(Locale.ROOT));
    }
    private void tableOptions(CreateTable t,boolean partial){
        if(sql.contains("/*!") || sql.contains("/*+"))return;
        if(SelectGuard.list(t.getColumnDefinitions()).isEmpty()){
            if(fixedSoarReview && (t.getLikeTable()!=null||t.getSelect()!=null)){
                // Table options from the CREATE AST exclude the LIKE source and the SELECT body.
                var opts=SelectGuard.list(t.getTableOptionsStrings());String engine=null;
                for(int i=0;i<opts.size();i++)if(opts.get(i).equalsIgnoreCase("ENGINE")){
                    if(++i<opts.size() && opts.get(i).equals("="))i++;
                    if(i>=opts.size())return;
                    engine=opts.get(i);
                    if(engine.length()>1 && "'\"`".indexOf(engine.charAt(0))>=0 && engine.charAt(0)==engine.charAt(engine.length()-1))
                        engine=engine.substring(1,engine.length()-1);
                    break;
                }
                if(disallowedEngine(engine))add("TBL.002",t.getTable(),"目标定义未指定许可的存储引擎。",
                        "仅核对声明；LIKE 或默认设置得到的实际引擎需另查元数据。");
            }
            return;
        }
        CreateOptionsRewrite.Options options;
        try{options=CreateOptionsRewrite.options(t,fixedSoarReview);}catch(IllegalArgumentException unknown){return;}
        var values=options.values();
        var table=t.getTable();
        var engine=values.get("ENGINE");
        if(disallowedEngine(engine==null?null:engine.image))
            add("TBL.002",table,engine==null?"未显式指定表的存储引擎。":"表引擎 "+engine.image+" 未列在许可清单。","确认部署默认值与引擎需求，不直接更换引擎。");
        if(!partial&&!values.containsKey("COMMENT"))add("CLA.011",table,"未声明表注释。","可注明该表的用途和重要数据约定。");
        var seed=values.get("AUTO_INCREMENT");
        if(seed!=null && new java.math.BigInteger(seed.image).compareTo(java.math.BigInteger.ONE)>0)
            add("TBL.004",table,"自增起点大于 1。","确认是否有意预留编号，不自动重置。");
        for(var kind:List.of("CHARSET","COLLATE")){
            var value=values.get(kind);if(value==null)continue;
            var span=new Evidence.Span(value.absoluteBegin-1,value.absoluteEnd-1);
            characters.check(kind,value.image,Evidence.sql(span,"fragment",sql.substring(span.start(),span.end()),"sql"),"",findings);
        }
    }
    // JSqlParser column definitions do not carry spans. Locate the real target
    // table token and identify the column by its AST name in the message.
    static boolean isLob(String type){return LOBS.contains(type.toUpperCase(Locale.ROOT));}
    private static final Set<String> LOBS=Set.of("BLOB","TINYBLOB","MEDIUMBLOB","LONGBLOB","TEXT","TINYTEXT","MEDIUMTEXT","LONGTEXT");
    private static final Set<String> FIXED_PASSWORD_TYPES=Set.of("CHAR","VARCHAR","BINARY","VARBINARY","TEXT","BLOB","TINYTEXT","TINYBLOB","MEDIUMTEXT","MEDIUMBLOB");
    private static final java.util.regex.Pattern PASSWORD_WORD=java.util.regex.Pattern.compile("password|pwd",java.util.regex.Pattern.CASE_INSENSITIVE);
    private boolean passwordTextChecked;
    private void fixedPasswordText(Table table){
        if(passwordTextChecked)return;
        passwordTextChecked=true;
        var root=table.getASTNode();if(root==null)return;
        while(root.jjtGetParent() instanceof net.sf.jsqlparser.parser.SimpleNode parent)root=parent;
        for(var t=root.jjtGetFirstToken();t!=null && t.kind!=0;t=t.next){
            var m=PASSWORD_WORD.matcher(t.image);
            if(!m.find())continue;
            int offset=t.absoluteBegin-1, start=offset+m.start(),end=offset+m.end();
            if(start<0 || end>sql.length() || !sql.regionMatches(true,start,m.group(),0,end-start))return;
            findings.add(new Finding("SEC.002",Finding.Severity.WARNING,"列类型和 DDL 文本命中固定版凭据提示。",
                    List.of(Evidence.sql(new Evidence.Span(start,end),"credential_text",true,"sql")),
                    "关键词与字符或二进制列可能位于不同位置；这不是明文存储的证据，不读取列值。"));
            return;
        }
    }
    private void columns(Table table,List<? extends ColumnDefinition> columns,List<DdlLocations.Part> parts,
                         boolean fixedPasswordOperation){
        if(columns.isEmpty())return;
        var owner=OfflineInput.fragment(sql,table);
        for(int i=0;i<columns.size();i++){
            var c=columns.get(i);
            var at=parts.size()<columns.size()?owner:parts.get(i).column(sql,c.getColumnName(),owner);
            column(table,c,at,fixedPasswordOperation);
        }
    }
    private void column(Table table,ColumnDefinition column,Evidence at,boolean fixedPasswordOperation){
        var data=column.getColDataType();
        if(data==null || data.getDataType()==null)return;
        String declared=data.getDataType().toUpperCase(Locale.ROOT);
        int paren=declared.indexOf('(');
        String type=(paren<0?declared:declared.substring(0,paren)).trim();
        String name=column.getColumnName();
        schemaName(at,name);
        String lower=unquote(name).toLowerCase(Locale.ROOT);
        if(fixedSoarReview && fixedPasswordOperation && FIXED_PASSWORD_TYPES.contains(type))fixedPasswordText(table);
        if(!fixedSoarReview && (lower.contains("password") || lower.contains("pwd")) &&
                (Set.of("CHAR","VARCHAR","BINARY","VARBINARY").contains(type) || isLob(type)))
            add("SEC.002",at,name+" 是凭据相关名称的字符或二进制列。",
                    "核对实际是否保存合适的带盐密码哈希；仅凭列定义不能判断是否明文，不读取数据。");
        var specs=SelectGuard.list(column.getColumnSpecs()).stream().map(v->v.toUpperCase(Locale.ROOT)).toList();
        boolean largeObject=LOBS.contains(type);
        if(SourceTokenReview.idName(name) && (type.equals("VARCHAR") || type.endsWith("TEXT")))
            add("LIT.003",at,name+" 是文本类型的 ID 列。","核对一行是否存储多个 ID；单值字符标识可以是合理设计。");
        boolean auto=specs.contains("AUTO_INCREMENT");
        if(auto && !specs.contains("UNSIGNED") && !List.of(declared.split("\\s+")).contains("UNSIGNED"))
            add("COL.003",at,name+" 的自增列未指定 UNSIGNED。","核对范围、外键类型和客户端映射后再考虑变更。");
        if(!auto && !largeObject && !specs.contains("DEFAULT") && !specs.contains("GENERATED") && !specs.contains("AS"))
            add("COL.004",at,name+" 未声明显式默认值。","确认省略此字段时的业务约定，不为必填值随意造默认值。");
        if(!specs.contains("COMMENT"))
            add("COL.005",at,name+" 未声明列注释。","为单位、枚举值或其他非显然的业务约定补充说明。");
        if(type.equals("CHAR") || type.equals("BINARY"))
            add("COL.008",at,name+" 使用定长类型 "+type+"。","长度确实固定时可保留；改为变长前检查填充语义。");
        if(Set.of("FLOAT","DOUBLE","REAL","DECIMAL","NUMERIC").contains(type))
            add("COL.009",at,name+" 的数值类型为 "+type+"。",Set.of("DECIMAL","NUMERIC").contains(type)
                    ?"这是精确数值类型；确认总位数与小数位数符合业务精度。":"核对近似浮点是否满足精确比较和金额计算要求。");
        String baseType=type.split("\\s+",2)[0].toLowerCase(Locale.ROOT);
        if(policy.discouragedColumnTypes().contains(baseType))add("COL.018",at,name+" 使用了策略列出的 "+baseType+" 类型。",
                "核对团队策略和实际值域；不自动替换类型。");
        if(data.getCharacterSet()!=null || specs.contains("COLLATE") || specs.contains("CHARSET")
                || java.util.Collections.indexOfSubList(specs,List.of("CHARACTER","SET"))>=0)
            add("COL.014",at,name+" 显式指定列级字符集或排序规则。","确认是否需要覆盖表默认值及列间比较的兼容性。");
        else if(Set.of("BINARY","VARBINARY","TINYBLOB","BLOB","MEDIUMBLOB","LONGBLOB","JSON").contains(type))
            add("COL.014",at,name+" 的 "+type+" 类型在固定版 SOAR 解析器中自带字符域标记。",
                "这是类型隐含的解析器标记，不代表 SQL 显式覆盖了表字符集；不建议据此添加或更改 COLLATE。");
        int defaultAt=specs.indexOf("DEFAULT");
        if(largeObject && defaultAt>=0 && defaultAt+1<specs.size() && specs.get(defaultAt+1).startsWith("'"))
            add("COL.015",at,name+" 显式设置了字符串字面量作为大对象默认值。","核对目标版本对默认表达式的支持，以及 NULL 与空值的业务语义。");
        var args=SelectGuard.list(data.getArgumentsStringList());
        String len=args.size()==1?args.getFirst():paren>=0 && declared.endsWith(")")?declared.substring(paren+1,declared.length()-1).trim():"";
        if(len.matches("[0-9]+")){
            var width=new java.math.BigInteger(len);
            if(type.equals("VARCHAR") && width.compareTo(java.math.BigInteger.valueOf(limits.get(VARCHAR_CHARACTERS)))>0)
                add("COL.017",at,name+" 的 VARCHAR 长度超过 "+limits.get(VARCHAR_CHARACTERS)+"。","核对长度上限及索引字节预算，不截断已有值。");
            if(width.signum()>0 && (Set.of("INT","INTEGER").contains(type) && !Set.of("10","11").contains(width.toString())
                    || type.equals("BIGINT") && !width.toString().equals("20")))
                add("COL.016",at,name+" 指定非惯用的整数显示宽度。","显示宽度不是存储范围，不据此推断节省空间。");
        }
        if(Set.of("ENUM","SET","BIT").contains(type))
            add("COL.010",at,name+" 使用 "+type+"。","核对值域、扩展方式与应用侧解码需求。");
        if(largeObject
                && java.util.Collections.indexOfSubList(specs,List.of("NOT","NULL"))>=0)
            add("COL.012",at,name+" 为非空大对象。","检查空值与空内容的业务差异，不自动修改约束。");
        if(type.equals("TIMESTAMP") && !specs.contains("DEFAULT"))
            add("COL.013",at,name+" 未显式指定 TIMESTAMP 默认值。","确认未提供值时应写入什么。");
        if(Set.of("TIME","TIMESTAMP","DATETIME").contains(type)
                && (declared.matches("[A-Z]+\\s*\\(\\s*0*[1-6]\\s*\\)") || SelectGuard.list(data.getArgumentsStringList()).stream().anyMatch(v->v.matches("0*[1-6]"))))
            add("COL.019",at,name+" 保留小数秒。","根据精度和存储需求评估，不截断现有时间值。");
    }
    private void fixedDuplicate(Table target,boolean replace){
        var node=target.getASTNode();
        if(node==null)return;
        for(var t=node.jjtGetLastToken().next;t!=null && t.kind!=0;t=t.next){
            if(!t.image.equalsIgnoreCase("ON"))continue;
            var end=t;boolean match=true;
            for(String word:List.of("DUPLICATE","KEY","UPDATE")){
                end=end.next;
                if(end==null || !word.equalsIgnoreCase(end.image)){match=false;break;}
            }
            if(!match)continue;
            var span=new Evidence.Span(t.absoluteBegin-1,end.absoluteEnd-1);
            findings.add(new Finding("LCK.002",Finding.Severity.WARNING,"写入含重复键更新子句。",
                    List.of(Evidence.sql(span,"duplicate_key_clause",true,"sql")),
                    "检查唯一键冲突和并发更新语义；此提示不是实际发生锁等待的证据。"));
            if(replace)fixedWriteSyntax(span,"REPLACE_ON_DUPLICATE");
            return;
        }
    }
    private void fixedWriteSyntax(Evidence.Span span,String feature){
        findings.add(new Finding("ERR.000",Finding.Severity.WARNING,"固定版解析器不接受此写入语法。",
                List.of(Evidence.sql(span,"fixed_write_syntax_"+feature,true,"sql")),
                "仅记录离线解析器差异，不代表服务端已报错；不执行或修复此写入。"));
    }
    private void insertSource(Table table,Select source,boolean named,boolean assignments){
        if(!named && !assignments)add("COL.002",table,"未指定目标列。","使用与输入值对应的显式目标列。");
        int count=assignments && fixedSoarReview?1:0;
        if(source instanceof Values v){
            var rows=v.getExpressions();
            LiteralReview.precision(sql,rows,findings);
            // A single VALUES tuple is itself a parenthesized expression list.
            count=rows instanceof ParenthesedExpressionList<?>?1:rows.size();
        }else if(source!=null && fixedSoarReview){
            Select inner=source instanceof net.sf.jsqlparser.statement.select.ParenthesedSelect p?p.getSelect():source;
            if(inner instanceof net.sf.jsqlparser.statement.select.ParenthesedSelect){
                var open=inner.getASTNode().jjtGetFirstToken();
                fixedWriteSyntax(new Evidence.Span(open.absoluteBegin-1,open.absoluteEnd-1),"NESTED_INSERT_SOURCE");
            }else if(source!=inner && inner instanceof net.sf.jsqlparser.statement.select.SetOperationList){
                var open=source.getASTNode().jjtGetFirstToken();
                fixedWriteSyntax(new Evidence.Span(open.absoluteBegin-1,open.absoluteEnd-1),"PARENTHESIZED_UNION_SOURCE");
            }else if(!SelectGuard.list(inner.getWithItemsList()).isEmpty()){
                for(var token=table.getASTNode().jjtGetLastToken().next;token!=null && token.kind!=0;token=token.next){
                    if(!token.image.equalsIgnoreCase("WITH"))continue;
                    fixedWriteSyntax(new Evidence.Span(token.absoluteBegin-1,token.absoluteEnd-1),"CTE_INSERT_SOURCE");
                    break;
                }
            }else if(inner instanceof net.sf.jsqlparser.statement.select.PlainSelect)
                add("LCK.001",inner,"写入行直接取自 SELECT。","检查实际隔离级别、读取路径和事务规模；不据此断言锁等待。");
        }else if(source!=null)
            add("LCK.001",table,"写入使用查询结果。","根据隔离级别、访问路径及事务规模评估并发影响。");
        if(count>limits.get(VALUES_ROWS)){
            var target=OfflineInput.fragment(sql,table);
            findings.add(new Finding("ARG.012",Finding.Severity.WARNING,"输入 "+count+" 行，超过批量阈值 "+limits.get(VALUES_ROWS)+"。",
                    List.of(target,Evidence.sql(target.span(),"input_row_count",count,"rows")),
                    "输入行数不是实际影响行数；结合事务原子性和网络往返评估批次大小。"));
        }
    }
    private void add(String code,ASTNodeAccess location,String message,String advice){
        add(code,OfflineInput.fragment(sql,location),message,advice);
    }
    private void add(String code,Evidence location,String message,String advice){
        findings.add(new Finding(code,Finding.Severity.WARNING,message,List.of(location),advice));
    }
}
