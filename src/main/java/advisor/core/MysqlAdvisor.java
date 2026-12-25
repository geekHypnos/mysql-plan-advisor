package advisor.core;

import java.sql.*;
import advisor.internal.IndexEvidence;
import java.util.*;
import net.sf.jsqlparser.util.TablesNamesFinder;

public final class MysqlAdvisor {
    // SOAR's raw callback uses RE2 ASCII whitespace and a prefix, not an SQL token boundary.
    // Keep only the command in evidence (never include the database identifier).
    private static final java.util.regex.Pattern CLIENT_COMMAND =
            java.util.regex.Pattern.compile("^(USE(?=[ \\t\\n\\f\\r])|SHOW[ \\t\\n\\f\\r]+DATABASES)",java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Offline client-text lint only; an empty finding list does not certify a valid statement. */
    public List<Finding> reviewClientDelimiter(String text){return reviewClientDelimiter(text,";");}
    public List<Finding> reviewClientDelimiter(String text,String delimiter){
        Objects.requireNonNull(text);
        if(delimiter==null || delimiter.isBlank())throw new IllegalArgumentException("Expected a client delimiter");
        var command=CLIENT_COMMAND.matcher(text);
        if(!command.find() || text.endsWith(delimiter))return List.of();
        var evidence=Evidence.sql(new Evidence.Span(0,command.end()),"fragment",command.group(),"sql");
        return List.of(new Finding("LIT.004",Finding.Severity.INFO,"客户端命令文本未以指定分隔符结束。",
                List.of(evidence),"检查客户端脚本的命令边界；不自动拆分或执行后续文本。"));
    }
    public TraditionalPlan inspectTraditionalPlan(String text){return inspectTraditionalPlan(text,TraditionalPlan.Options.DEFAULT);}
    public TraditionalPlan inspectTraditionalPlan(String text,TraditionalPlan.Options options){return TraditionalPlanReader.read(text,options);}
    public TraditionalPlan explainTraditional(Connection borrowed,String sql) throws SQLException {
        return explainTraditional(borrowed,sql,TraditionalPlan.Options.DEFAULT,TraditionalPlan.Capture.NONE);
    }
    /** Borrow exclusively for this call: SHOW WARNINGS and Last_query_cost are session-local. */
    public TraditionalPlan explainTraditional(Connection borrowed,String sql,TraditionalPlan.Options rules,TraditionalPlan.Capture capture) throws SQLException {
        return TraditionalPlanCapture.read(borrowed,SelectGuard.parseOnline(sql),Objects.requireNonNull(rules),Objects.requireNonNull(capture));
    }
    public OfflineSqlCandidate joinMembership(Connection borrowed,String sql){return MembershipJoin.rewrite(borrowed,sql);}
    /** Explicit offline comparison with SOAR's single-table rewrite, without uniqueness proof. */
    public OfflineSqlCandidate previewUnprovenDistinctStar(String sql){return DistinctStar.previewUnproven(sql);}
    public OfflineSqlCandidate removeDistinctStar(Connection borrowed,String sql) throws SQLException {return DistinctStar.remove(borrowed,sql);}
    public OfflineSqlCandidate previewUnprovenCountStar(String sql){return FixedCountStar.preview(sql);}
    public OfflineSqlCandidate rewriteCountStar(Connection borrowed,String sql) throws SQLException {return CountStar.expand(borrowed,sql);}
    public OfflineSqlCandidate nameInsertColumns(Connection borrowed,String sql) throws SQLException {return InsertColumns.expand(borrowed,sql);}
    /** Like nameInsertColumns, but allow read-only source projection metadata to resolve wildcards. */
    public OfflineSqlCandidate nameInsertColumnsFromProjection(Connection borrowed,String sql) throws SQLException {
        return InsertColumns.resolveSource(borrowed,sql);
    }
    /** Non-equivalent write repair, never executed or selected by the normal INSERT_COLUMNS rule. */
    public OfflineSqlCandidate previewInsertPrefix(Connection borrowed,String sql,List<String> intendedPrefix) throws SQLException {
        return InsertColumns.previewPrefix(borrowed,sql,intendedPrefix);
    }
    public OfflineSqlCandidate expandSelectStar(Connection borrowed,String sql) throws SQLException {return StarExpansion.expand(borrowed,sql);}
    public OfflineSqlCandidate previewTruncate(String sql,boolean acceptsDdlSemantics){return TruncateRewrite.preview(sql,acceptsDdlSemantics);}
    public OfflineSqlCandidate previewDml(String sql){return DmlPreview.create(sql);}
    /** Compare bound operand definitions without executing the SELECT or requiring EXPLAIN to succeed. */
    public AnalysisReport reviewComparisons(Connection borrowed,String sql){
        return boundComparisonReview(borrowed,SelectGuard.parseForComparisons(sql));
    }
    /** Attested local workload: compare dictionary definitions only, never submit the input SELECT. */
    public PreparedMetadataAudit prepareLocalComparisons(String sql){
        var branches=SelectGuard.parseForComparisons(sql);
        requireLocalReadTables(branches);
        return c->{
            var report=boundComparisonReview(c,branches);
            if(!report.warnings().isEmpty())throw new IllegalArgumentException("无法确认比较操作数的持久表定义。");
            return report.findings();
        };
    }
    /** Only conditions on the read side; never execute or EXPLAIN the supplied write. */
    public AnalysisReport reviewMutationComparisons(Connection borrowed,String sql){
        return boundComparisonReview(borrowed,MutationIndexSources.blocks(sql,true));
    }
    private static AnalysisReport boundComparisonReview(Connection borrowed,List<ParsedQuery> branches){
        var metadata=MetadataReader.forComparisons(Objects.requireNonNull(borrowed),readTables(branches));
        var facts=ColumnResolver.resolve(branches,metadata.columns());
        var defs=metadata.boundColumns(facts);
        var hits=new ArrayList<Finding>();
        ComparisonReview.inspectUsing(facts,metadata,hits);
        for(var fact:facts.predicates())ComparisonReview.inspect(fact,defs,hits,ComparisonReview.Mode.LITERAL_FAMILIES);
        return new AnalysisReport(hits,List.of(),List.of(),metadata.warnings());
    }
    /** Keyset page within one exact schema (null: this connection's current database). Never reads table rows. */
    public SchemaIndexPage reviewSchemaIndexes(Connection borrowed,String schema,String afterTable,int maxTables)throws SQLException{
        return SchemaIndexReview.page(borrowed,schema,afterTable,maxTables);
    }
    /** Read the session's index names for a qualified candidate; return text only, never reserve or apply it. */
    /** Same-table proposals, in order; names are checked against installed and preceding proposed keys, not reserved. */
    public List<String> previewAddIndexNames(Connection borrowed,List<IndexCandidate> candidates,String prefix)throws SQLException{
        return ExistingIndexReview.previewNames(Objects.requireNonNull(borrowed),List.copyOf(candidates),prefix);
    }
    public String previewAddIndex(Connection borrowed,IndexCandidate candidate,String preferredName)throws SQLException{
        return ExistingIndexReview.previewAdd(Objects.requireNonNull(borrowed),Objects.requireNonNull(candidate),preferredName);
    }
    /** Advisory only: query the current session's read-source definitions, never EXPLAIN or execute a write. */
    public AnalysisReport reviewMutationIndexes(Connection borrowed,String sql,AnalyzeOptions options){
        return boundIndexReview(borrowed,MutationIndexSources.blocks(sql,true),options);
    }
    @FunctionalInterface public interface PreparedIndexRead {
        AnalysisReport inspect(Connection c);
        default AnalysisReport inspectForWorkload(Connection c)throws SQLException{return inspect(c);}
        default AnalysisReport inspectForWorkload(Connection c,List<IndexEvidence> evidence)throws SQLException{
            return inspectForWorkload(c);
        }
        /** True if admission specifically forbids upgrading metadata review to a row sample. */
        default boolean catalogOnly(){return false;}
    }
    /** Admit the complete write offline; the returned operation only inspects the captured read-side AST. */
    public PreparedIndexRead prepareWorkloadWriteIndexes(String sql){
        return prepareWorkloadWriteIndexes(sql,AnalyzeOptions.DEFAULT);
    }
    public PreparedIndexRead prepareWorkloadWriteIndexes(String sql,AnalyzeOptions options){
        var branches=MutationIndexSources.blocks(sql,true);
        // Includes the destination even when it contributes no read-side columns.
        Set<String> all=new TablesNamesFinder().getTables(OfflineInput.single(JoinedWritePreview.normalizeUsingDelete(sql)));
        if(all.stream().anyMatch(name->name.contains(".")))throw new IllegalArgumentException("不重定向写语句中的限定表。");
        return new PreparedIndexRead(){
            public AnalysisReport inspect(Connection c){return boundIndexReview(c,branches,options);}
            public AnalysisReport inspectForWorkload(Connection c,List<IndexEvidence> evidence){
                return boundIndexReview(c,branches,options,evidence);
            }
        };
    }
    public static final class DoubleQuoteModeRequired extends IllegalArgumentException {
        DoubleQuoteModeRequired(){super("需要独立确认双引号在来源会话中的含义。");}
    }
    /** Capture only local SELECT sources; this is not authority to EXPLAIN or run the sample. */
    public PreparedIndexRead prepareWorkloadQueryIndexes(String sql,AnalyzeOptions options){
        return prepareWorkloadQueryIndexes(sql,options,null,false);
    }
    /** Metadata only. Caller has verified this exact database is both the attested source
     * and the connected target. Null preserves the unqualified-only contract.
     * Only an independent source-session attestation may enable a literal view. */
    public PreparedIndexRead prepareWorkloadQueryIndexes(String sql,AnalyzeOptions options,String exactDatabase,boolean sourceDoubleQuoteLiterals){
        String view=sourceDoubleQuoteLiterals?SelectGuard.indexLiteralView(sql):sql;
        var read=SelectGuard.catalogRead(view);
        var branches=read.branches();
        boolean onlyCatalog=requireLocalReadTables(branches,exactDatabase) || !view.equals(sql) || read.metadataOnly();
        return new PreparedIndexRead(){
            public AnalysisReport inspect(Connection c){return boundIndexReview(c,branches,options);}
            public AnalysisReport inspectForWorkload(Connection c)throws SQLException{
                return inspectForWorkload(c,null);
            }
            public AnalysisReport inspectForWorkload(Connection c,List<IndexEvidence> evidence)throws SQLException{
                if(onlyCatalog || !options.fixedSortPolicy() || branches.size()<2 || options.maxIndexColumns()==0)
                    return boundIndexReview(c,branches,options,evidence);
                var metadata=MetadataReader.read(c,readTables(branches),evidence!=null);
                var facts=ColumnResolver.resolve(branches,metadata.columns());
                var advisor=IndexAdvisor.prepare(facts,metadata,options,evidence!=null);
                var display=advisor.unionDisplay(c,facts,options);
                return boundIndexReview(branches,options,metadata,facts,advisor,display,evidence);
            }
            public boolean catalogOnly(){return onlyCatalog;}
        };
    }
    private static void requireLocalReadTables(List<ParsedQuery> branches){
        requireLocalReadTables(branches,null);
    }
    private static boolean requireLocalReadTables(List<ParsedQuery> branches,String exactDatabase){
        var names=readTables(branches);
        if(names.isEmpty() || names.stream().anyMatch(name->{
            int dot=name.indexOf('.');
            if(dot>=0 && !name.substring(0,dot).equals(exactDatabase))return true;
            String table=name.substring(dot+1);
            return !MetadataReader.validName(table) || !table.matches("[A-Za-z_][A-Za-z_0-9]*");
        }))
            throw new IllegalArgumentException("只检查来源明确且库名可确认的本库基础表。");
        return names.stream().anyMatch(name->name.indexOf('.')>=0);
    }
    /** Metadata-only review of the SELECT index grammar, including independent UNION branches. */
    public AnalysisReport reviewQueryIndexes(Connection borrowed,String sql,AnalyzeOptions options){
        return boundIndexReview(borrowed,SelectGuard.parseForIndexHints(sql,true),options);
    }
    private static AnalysisReport boundIndexReview(Connection borrowed,List<ParsedQuery> branches,AnalyzeOptions options){
        return boundIndexReview(borrowed,branches,options,null);
    }
    private static AnalysisReport boundIndexReview(Connection borrowed,List<ParsedQuery> branches,AnalyzeOptions options,List<IndexEvidence> evidence){
        Objects.requireNonNull(borrowed);Objects.requireNonNull(options);
        if(options.maxIndexColumns()==0)return new AnalysisReport(List.of(),List.of(),List.of(),List.of("maxIndexColumns=0：未请求索引候选。"));
        var metadata=MetadataReader.read(borrowed,readTables(branches),evidence!=null);
        var facts=ColumnResolver.resolve(branches,metadata.columns());
        return boundIndexReview(branches,options,metadata,facts,IndexAdvisor.prepare(facts,metadata,options,evidence!=null),null,evidence);
    }
    private static AnalysisReport boundIndexReview(List<ParsedQuery> branches,AnalyzeOptions options,MetadataReader metadata,
            QueryFacts facts,IndexAdvisor advisor,AnalysisReport.FixedIndexView display,List<IndexEvidence> evidence){
        var keys=new ArrayList<Finding>();
        var defs=metadata.boundColumns(facts);
        ComparisonReview.inspectUsing(facts,metadata,keys);
        for(var predicate:facts.predicates())ComparisonReview.inspect(predicate,defs,keys,ComparisonReview.Mode.LITERAL_FAMILIES);
        for(var q:branches)if(q.ast().getGroupBy()!=null || q.ast().getOrderByElements()!=null)
            keys.addAll(SqlRules.fixedKeys(q,branches.size()==1?facts:ColumnResolver.resolve(List.of(q),metadata.columns()),metadata));
        var physical=advisor.candidates(options,Map.of(),0,evidence);
        return new AnalysisReport(keys,physical,List.of(),metadata.warnings(),advisor.omissions(),
                display!=null?display:advisor.fixedReferences(options,physical));
    }
    private static Set<String> readTables(List<ParsedQuery> branches){
        var tables=new TreeSet<String>();
        for(var branch:branches)tables.addAll(branch.physicalTables());
        tables.removeIf("DUAL"::equalsIgnoreCase); // unqualified dummy FROM has no dictionary
        return tables;
    }
    /** An upstream display target that did not yield a physical hint. Not an index candidate. */
    public record FixedIndexReference(String target,String column,Evidence.Span span){
        public String preview(String prefix){
            var ddl=new IndexCandidate(target,List.of(column),"","");
            return ddl.previewAddIndex(ddl.suggestedName(prefix));
        }
    }
    public record OfflineIndexReview(List<OfflineIndexHint> hints,List<AnalysisReport.IndexSuffixOmission> omissions,
                                     List<FixedIndexReference> unattachedFixedReferences){
        public OfflineIndexReview(List<OfflineIndexHint> hints,List<AnalysisReport.IndexSuffixOmission> omissions){
            this(hints,omissions,List.of());
        }
        public OfflineIndexReview{hints=List.copyOf(hints);omissions=List.copyOf(omissions);unattachedFixedReferences=List.copyOf(unattachedFixedReferences);}
    }
    public OfflineIndexReview inspectIndexHintReport(String sql,boolean mutation,boolean fixedNoEnv){
        return OfflineIndexes.review(sql,mutation,fixedNoEnv);
    }
    public List<OfflineIndexHint> inspectMutationIndexHints(String sql){return inspectIndexHintReport(sql,true,false).hints();}
    /** Fixed index-advisor comparison without a catalog or a default database; previews always name the source table. */
    public List<OfflineIndexHint> inspectFixedNoEnvIndexHints(String sql,boolean mutation){return inspectIndexHintReport(sql,mutation,true).hints();}
    public List<OfflineIndexHint> inspectIndexHints(String sql){return inspectIndexHintReport(sql,false,false).hints();}
    /** Explicit review text only: the caller has checked dependencies and accepts the DDL semantics. */
    public String previewDropCoveredIndex(Connection borrowed,String table,String oldName,String retainedName,boolean dependenciesReviewed){
        return ExistingIndexReview.previewDropCovered(borrowed,table,oldName,retainedName,dependenciesReviewed);
    }
    public ExistingIndexReport reviewExistingIndexes(Connection borrowed,String table){return ExistingIndexReview.inspect(borrowed,table);}
    public OfflineSqlCandidate removeDmlOrderBy(String sql,boolean orderIndependent){return DmlOrderRewrite.remove(sql,orderIndependent);}
    /** Offline only; selecting an ACCEPT_* rule explicitly grants that rule's business precondition. */
    public SelectRewriteSequence rewriteSelect(String sql,Set<SelectRewriteSequence.Rule> enabled){
        return SelectRewriteSequence.apply(null,sql,enabled);
    }
    /** Read only the metadata required by enabled rules; never execute the input or a candidate. */
    public SelectRewriteSequence rewriteSelect(Connection borrowed,String sql,Set<SelectRewriteSequence.Rule> enabled){
        return SelectRewriteSequence.apply(Objects.requireNonNull(borrowed),sql,enabled);
    }
    /** No execution. Each enabled ACCEPT_* name grants only that rule's stated business precondition. */
    public StatementRewriteSequence rewriteStatement(String sql,Set<StatementRewriteSequence.Rule> enabled){
        return StatementRewriteSequence.apply(null,sql,enabled,false);
    }
    /** The client terminator is used only on the final offline formatting step. */
    public StatementRewriteSequence rewriteStatement(String sql,Set<StatementRewriteSequence.Rule> enabled,String delimiter){
        return StatementRewriteSequence.apply(null,sql,enabled,false,delimiter);
    }
    public StatementRewriteSequence rewriteStatement(Connection borrowed,String sql,Set<StatementRewriteSequence.Rule> enabled){
        return StatementRewriteSequence.apply(Objects.requireNonNull(borrowed),sql,enabled,false);
    }
    public OfflineSqlCandidate standardize(String sql){return SurfaceRewrite.standard(sql);}
    public OfflineSqlCandidate finishDelimiter(String sql,String delimiter){return SurfaceRewrite.delimiter(sql,delimiter);}
    public OfflineSqlCandidate removeTrueFilters(String sql){return ConstantFilter.remove(sql);}
    public OfflineSqlCandidate removePredicateParentheses(String sql){return PredicateParentheses.remove(sql);}
    /** Offline reference only. The upstream NOT IN output can contain an unbound column. */
    public OfflineSqlCandidate previewUnprovenMembership(String sql){return MembershipJoin.reference(sql);}
    public OfflineSqlCandidate previewUnprovenOrToIn(String sql){return FixedOrToIn.preview(sql);}
    public OfflineSqlCandidate previewUnprovenGroupedHaving(String sql){return GroupedHaving.preview(sql);}
    public OfflineSqlCandidate pushHaving(String sql){return HavingRewrite.push(sql);}
    public OfflineSqlCandidate pushHaving(Connection borrowed,String sql){return HavingRewrite.push(Objects.requireNonNull(borrowed),sql);}
    public OfflineSqlCandidate rewriteUnorderedGroups(String sql,boolean acceptsUnordered){return UnorderedGroups.rewrite(sql,acceptsUnordered);}
    public OfflineSqlCandidate rewriteUnionAll(String sql,boolean duplicatesAccepted){return UnionAllRewriter.rewrite(sql,duplicatesAccepted);}
    public OfflineSqlCandidate normalizeIntegerWidths(String sql,boolean legacyWidthRequested){return IntegerWidths.normalize(sql,legacyWidthRequested);}
    public OfflineSqlCandidate resetCreateAutoIncrement(String sql,boolean acceptsNewSequence){return CreateOptionsRewrite.rewrite(sql,CreateOptionsRewrite.Option.AUTO_INCREMENT,acceptsNewSequence);}
    public OfflineSqlCandidate rewriteCreateEngine(String sql,boolean acceptsEngineChange){return CreateOptionsRewrite.rewrite(sql,CreateOptionsRewrite.Option.ENGINE,acceptsEngineChange);}
    public OrderedDdlReview reviewOrderedDdl(List<String> statements,boolean merge,boolean acceptsChangedDdlBoundaries){return AlterMerger.ordered(statements,merge,acceptsChangedDdlBoundaries);}
    public AlterMergeCandidate mergeAlter(String sql){return AlterMerger.merge(sql);}
    /** Explicitly accept a final same-schema rename of the single table; never executes DDL. */
    public AlterMergeCandidate mergeAlter(String sql,boolean acceptTerminalRename){return AlterMerger.merge(sql,acceptTerminalRename);}
    public List<AlterMergeCandidate> mergeAlterByTable(String sql,boolean independentTables){return AlterMerger.groups(sql,independentTables);}
    public List<Finding> reviewAlterLobCount(Connection borrowed,String sql){return reviewAlterLobCount(borrowed,sql,ReviewLimits.DEFAULT);}
    public List<Finding> reviewAlterLobCount(Connection borrowed,String sql,ReviewLimits limits){return AlterLobReview.inspect(borrowed,sql,limits.get(ReviewLimits.Limit.LOB_COLUMNS));}
    /** Prepared offline; implementations issue only SHOW CREATE TABLE for local target names. */
    @FunctionalInterface public interface PreparedMetadataAudit{List<Finding> inspect(Connection c);}
    public PreparedMetadataAudit prepareWorkloadMetadata(String sql){return prepareWorkloadMetadata(sql,ReviewLimits.DEFAULT);}
    public PreparedMetadataAudit prepareWorkloadMetadata(String sql,ReviewLimits limits){return prepareWorkloadMetadata(sql,limits,false);}
    public PreparedMetadataAudit prepareWorkloadMetadata(String sql,ReviewLimits limits,boolean fixedOperands){
        var lexer=net.sf.jsqlparser.parser.CCJSqlParserUtil.newParser(sql);
        return switch(lexer.getNextToken().image.toUpperCase(Locale.ROOT)){
            case "CREATE" -> prepareInheritedKey(sql);
            case "UPDATE" -> UpdateKeyReview.prepare(sql,true,fixedOperands);
            case "ALTER" -> AlterLobReview.prepare(sql,limits.get(ReviewLimits.Limit.LOB_COLUMNS),true);
            default -> null;
        };
    }
    /** Preflight for the workload dictionary-only route; this is never authority to submit the input SQL. */
    @FunctionalInterface public interface PreparedLocalRewrite{OfflineSqlCandidate build(Connection c)throws SQLException;}
    /** Only dictionary reads. Validate both sides before obtaining a connection. */
    @FunctionalInterface public interface PreparedLocalSteps{List<StatementRewriteSequence.Step> build(Connection c)throws SQLException;}
    public PreparedLocalSteps prepareLocalWriteProjection(String sql,boolean includeTargetColumns){
        return InsertColumns.prepareLocalProjection(sql,includeTargetColumns);
    }
    /** Metadata-only SELECT projection sequence. No EXPLAIN or sample execution. */
    public PreparedLocalSteps prepareLocalSelectProjection(String sql,Set<StatementRewriteSequence.Rule> rules){
        return StatementRewriteSequence.localProjection(sql,rules);
    }
    public Optional<PreparedLocalRewrite> prepareLocalRewriteMetadata(String sql,StatementRewriteSequence.Rule rule){
        if(rule==StatementRewriteSequence.Rule.INSERT_COLUMNS)return Optional.of(InsertColumns.prepareLocal(sql));
        if(rule==StatementRewriteSequence.Rule.STAR_TO_COLUMNS)return Optional.of(StarExpansion.prepareLocal(sql));
        if(rule==StatementRewriteSequence.Rule.COUNT_STAR)return Optional.of(CountStar.prepare(sql,true));
        if(rule==StatementRewriteSequence.Rule.SUB_TO_JOIN)return Optional.of(MembershipJoin.prepare(sql,true)::apply);
        if(!(OfflineInput.single(sql) instanceof net.sf.jsqlparser.statement.select.PlainSelect p) ||
                !(p.getFromItem() instanceof net.sf.jsqlparser.schema.Table t) || t.getSchemaName()!=null ||
                !SelectGuard.list(p.getJoins()).isEmpty() || p.getLimit()!=null ||
                ColumnResolver.resolve(new ParsedQuery(sql,p),Map.of()).blockCount()!=1)return Optional.empty();
        if(rule==StatementRewriteSequence.Rule.DISTINCT_STAR){
            return Optional.of(DistinctStar.prepare(sql));
        }
        if(rule==StatementRewriteSequence.Rule.HAVING && p.getHaving()!=null && p.getGroupBy()!=null){
            return Optional.of(GroupedHaving.prepare(sql,p,t)::apply);
        }
        return Optional.empty();
    }
    /** Metadata-only I20: never submit the DDL to the server. */
    public PreparedMetadataAudit prepareIndexNameAudit(String sql){return IndexNameHistory.prepareInstalled(sql);}
    private PreparedMetadataAudit prepareInheritedKey(String sql){
        String id="(?:[a-z_][a-z0-9_]*|`[a-z_][a-z0-9_]*`)";
        if(!sql.matches("(?i)\\s*CREATE\\s+TABLE\\s+"+id+"\\s+LIKE\\s+"+id+"\\s*;?\\s*"))return null;
        if(!(OfflineInput.single(sql) instanceof net.sf.jsqlparser.statement.create.table.CreateTable t)
                || t.getLikeTable()==null)return null;
        String src=t.getLikeTable().getName().replace("`","");
        var location=OfflineInput.fragment(sql,t.getLikeTable());
        return c->{
            var ddl=MetadataReader.persistentDefinition(c,new String[]{src}).orElse("");
            if(!ddl.startsWith("CREATE TABLE ") || ddl.contains("/*!") ||
                    !(OfflineInput.mutation(ddl) instanceof net.sf.jsqlparser.statement.create.table.CreateTable def)
                    || !src.equals(def.getTable().getName().replace("`",""))
                    || SelectGuard.list(def.getColumnDefinitions()).isEmpty())
                throw new IllegalArgumentException("无法确认 LIKE 源表的持久表定义。");
            return reviewMutationSql(ddl).stream().filter(f->f.code().equals("KEY.002"))
                    .map(f->new Finding(f.code(),f.severity(),"LIKE 源表定义未包含主键或唯一键。",
                            List.of(location),f.recommendation())).toList();
        };
    }
    public List<Finding> reviewUpdateKey(Connection borrowed,String sql){return UpdateKeyReview.inspect(borrowed,sql);}
    /** Lexical evidence only: not a grammar check and never an online admission decision. */
    public List<Finding> reviewIdentifierStyle(String sql){return SourceTokenReview.identifierStyle(sql);}
    public List<Finding> reviewMutationSql(String sql){return reviewMutationSql(sql,ReviewLimits.DEFAULT);}
    public List<Finding> reviewMutationSql(String sql,int maxFingerprintBytes){
        return reviewMutationSql(sql,maxFingerprintBytes,Set.of());
    }
    public List<Finding> reviewMutationSql(String sql,int maxFingerprintBytes,Set<String> allowedCollations){
        return reviewMutationSql(sql,new ReviewLimits(java.util.Map.of(ReviewLimits.Limit.FINGERPRINT_BYTES,maxFingerprintBytes)),allowedCollations);
    }
    public List<Finding> reviewMutationSql(String sql,ReviewLimits limits){return reviewMutationSql(sql,limits,Set.of());}
    public List<Finding> reviewMutationSql(String sql,ReviewLimits limits,Set<String> allowedCollations){
        return reviewMutationSql(sql,DdlReviewPolicy.DEFAULT.withAllowedCollations(allowedCollations),limits);
    }
    /** Per-request offline review; dictionary/DDL policy does not modify rewrite contracts. */
    public List<Finding> reviewMutationSql(String sql,DdlReviewPolicy policy,ReviewLimits limits){return reviewMutationSql(sql,policy,limits,false);}
    public List<Finding> reviewMutationSql(String sql,DdlReviewPolicy policy,ReviewLimits limits,boolean fixedSoarReview){
        Objects.requireNonNull(policy);
        int maxFingerprintBytes=limits.get(ReviewLimits.Limit.FINGERPRINT_BYTES);
        return FingerprintLength.append(ChainedComparison.review(sql,s->new MutationReview(s,policy,limits,fixedSoarReview).inspect(),fixedSoarReview),sql,maxFingerprintBytes);
    }
    /** GROUP BY alias diagnostics only; reads persistent definitions, never executes the statement. */
    public List<Finding> reviewGroupByAliases(Connection borrowed,String sql){
        Objects.requireNonNull(borrowed);
        var branches=SelectGuard.parseForGroupAliases(sql);
        for(var q:branches)if(ColumnResolver.resolve(q,Map.of()).blockCount()!=1)throw SelectGuard.unsupported();
        var definitions=new HashMap<String,Optional<String>>();
        var findings=new ArrayList<Finding>();
        for(var q:branches)findings.addAll(GroupAliasReview.review(q,t->definitions.computeIfAbsent(t,
                name->MetadataReader.persistentDefinition(borrowed,name.split("\\."))).orElse(null)));
        return List.copyOf(findings);
    }
    public List<Finding> reviewSql(String sql){return reviewSql(sql,ReviewLimits.DEFAULT);}
    public List<Finding> reviewSql(String sql,int maxFingerprintBytes){
        return reviewSql(sql,new ReviewLimits(java.util.Map.of(ReviewLimits.Limit.FINGERPRINT_BYTES,maxFingerprintBytes)));
    }
    public List<Finding> reviewSql(String sql,ReviewLimits limits){return reviewSql(sql,limits,false);}
    public List<Finding> reviewSql(String sql,ReviewLimits limits,boolean fixedSoarReview){
        int maxFingerprintBytes=limits.get(ReviewLimits.Limit.FINGERPRINT_BYTES);
        return FingerprintLength.append(ChainedComparison.review(sql,s->OfflineReview.review(s,limits,fixedSoarReview),fixedSoarReview),sql,maxFingerprintBytes);
    }
    /** For normalized Percona fingerprint TEXT, not raw SQL, a MySQL digest, or a hash. */
    public List<Finding> reviewPerconaFingerprint(String fingerprint,int maxBytes){
        return FingerprintLength.supplied(fingerprint,maxBytes);
    }
    public PlanComparison comparePlans(String originalJson,String candidateJson) {
        return PlanComparator.compare(originalJson,candidateJson);
    }
    public ExplainPlan parseExplain(String json) { return JsonPlanParser.parse(json); }
    public List<Finding> runRules(AnalysisInput input) {
        return report(SelectGuard.parse(input.sql()),input.plan(),input.options(),MetadataReader.EMPTY).findings();
    }
    public AnalysisReport analyzeExplain(String sql,String json){
        return report(SelectGuard.parseForInspect(sql),parseExplain(json),AnalyzeOptions.DEFAULT,MetadataReader.EMPTY);
    }
    public AnalysisReport analyze(Connection borrowed,String sql,AnalyzeOptions options) throws SQLException {
        return analyze(borrowed,SelectGuard.parseForAnalysis(sql),options);
    }
    /** Prepared offline before opening an isolated workload connection. An explicit database
     * qualifier is not remapped to the configured clone. This handle grants EXPLAIN, not execution. */
    public record PlannedAnalysis(AnalysisReport report,String originalPlanJson,int metadataWarningCount){
        public PlannedAnalysis(AnalysisReport report,String originalPlanJson){this(report,originalPlanJson,0);}
    }
    public record AutomaticAnalysis(PlannedAnalysis baseline, OptimizationCandidates alternatives){}
    public final class PreparedAnalysis {
        private final ParsedQuery parsed;
        private final AnalyzeOptions options;
        private final AutomaticShape extension;
        // One fixed business target per source. Physical table equality alone loses roles and join edges.
        private String issuedBusinessSql;
        private Connection issuedOn;
        private SqlRules.Matches boundMatches;
        /** Restrict a multi-choice comparison to edits on the proven leading column. */
        public boolean editsColumn(OptimizationCandidates.Choice choice,String column){
            if(boundMatches==null)return false;
            for(var edit:choice.edits()){
                for(var range:boundMatches.ranges())
                    if(range.code().equals(edit.rule()) && range.span().equals(edit.span()) &&
                       range.block()==edit.blockId() && column.equalsIgnoreCase(range.column().node().getColumnName()))return true;
                for(var or:boundMatches.orToIn())
                    if("OR_EQ_TO_IN".equals(edit.rule()) && or.predicate().span().equals(edit.span()) &&
                       or.terms().stream().anyMatch(t->t.ref().block()==edit.blockId() &&
                           column.equalsIgnoreCase(t.ref().node().getColumnName())))return true;
            }
            return false;
        }
        /** Both handles have already passed the online source guard. Never compare folded identifiers. */
        public boolean sameReplayShape(PreparedAnalysis peer){
            return extension!=null && peer!=null && extension.sameReplayShape(peer.extension);
        }
        public AutomaticShape extension(){return extension;}
        private PreparedAnalysis(ParsedQuery parsed,AnalyzeOptions options){this(parsed,options,null);}
        private PreparedAnalysis(ParsedQuery parsed,AnalyzeOptions options,AutomaticShape extension){
            this.parsed=parsed;this.options=Objects.requireNonNull(options);this.extension=extension;
        }
        public synchronized String explainGenerated(Connection c,String sql)throws SQLException{
            try{
                if(extension!=null && extension.business() && (issuedBusinessSql==null ||
                        !statement(sql).equals(issuedBusinessSql)))throw SelectGuard.unsupported();
                if(extension!=null && extension.expanded()){
                    if(c!=issuedOn)throw SelectGuard.unsupported();
                    issuedBusinessSql=null;
                    issuedOn=null;
                }
                var target=extension==null?SelectGuard.parseForAnalysis(sql):extension.parseGenerated(sql);
                if(!parsed.physicalTables().equals(target.physicalTables()))throw SelectGuard.unsupported();
                return ExplainReader.read(c,target);
            }catch(SQLException | RuntimeException failure){
                issuedBusinessSql=null;issuedOn=null;
                throw failure;
            }
        }
        private static String statement(String sql){return sql.strip().replaceFirst(";$","").stripTrailing();}
        public boolean hasQualifiedTable(){
            return parsed.physicalTables().stream().anyMatch(t->t.contains("."));
        }
        /** Reuse this admitted tree for dictionary-only comparison evidence; no plan or row execution. */
        public AnalysisReport comparisonDefinitions(Connection c){return boundComparisonReview(c,List.of(parsed));}
        public String ordinaryExplainSql(){return "EXPLAIN FORMAT=JSON "+parsed.sql();}
        public TraditionalPlan traditional(Connection c,TraditionalPlan.Options rules,TraditionalPlan.Capture capture)throws SQLException{
            return TraditionalPlanCapture.read(c,parsed,rules,capture);
        }
        /** Planning only: the caller must establish date integrity separately in the same snapshot. */
        public synchronized AutomaticAnalysis inspectAutomatic(Connection c,boolean validDates)throws SQLException{
            issuedBusinessSql=null;issuedOn=null;
            if(extension!=null && !extension.confirm(c))throw new IllegalArgumentException(extension.proofFailure());
            String json=ExplainReader.read(c,parsed);
            var md=MetadataReader.read(c,parsed.physicalTables(),parsed.ast().getGroupBy()!=null);
            var document=JsonPlanParser.document(json);
            var result=assess(parsed,JsonPlanParser.fromDocument(document,null),options,md);
            var report=result.report();
            boundMatches=result.matches();
            var alternatives=extension!=null?extension.fromReport(result.matches(),md,validDates,document,report):
                    OptimizationCandidates.generate(parsed,report,result.matches(),md,validDates);
            for(var choice:alternatives.choices())for(var edit:choice.edits()){
                var findings=new ArrayList<>(report.findings());
                if(edit.rule().equals(GroupPush.RULE)){
                    findings.add(new Finding(edit.rule(),Finding.Severity.INFO,"分组键等值条件可在分组前过滤。",
                            List.of(Evidence.sql(edit.span(),"having_group_key",true,"predicate")),GroupPush.ADVICE));
                }else if(extension!=null && extension.expanded() && findings.stream().noneMatch(f->f.code().equals(edit.rule()))){
                    String message=switch(edit.rule()){
                        case "YEAR_EQ_TO_RANGE" -> "保留 COUNT 原参数，将年度过滤改为同列半开范围。";
                        case GroupFilter.RULE -> "分组前过滤精确文本键，保留完整分组。";
                        case "OR_EQ_TO_IN" -> "同列等值析取可按列合并为 IN。";
                        case "POSITIVE_IN_SEMIJOIN" -> "正向 IN 可比较先过滤再去重的内键连接。";
                        default -> throw SelectGuard.unsupported();
                    };
                    findings.add(new Finding(edit.rule(),Finding.Severity.INFO,message,
                            List.of(Evidence.sql(edit.span(),"predicate",true,"predicate")),"以结果核对和实测收益决定是否采用。"));
                }else if(edit.rule().equals("POSITIVE_EXISTS_SEMIJOIN"))
                    findings.add(new Finding(edit.rule(),Finding.Severity.INFO,"单键相关 EXISTS 可比较内键去重连接。",
                        List.of(Evidence.sql(edit.span(),"correlated_equality",true,"predicate")),
                        "只在内表去重，保留外表重复行；以实测判断是否优于原生半连接。"));
                else continue;
                report=new AnalysisReport(findings,report.indexCandidates(),report.rewriteCandidates(),report.warnings(),
                        report.indexSuffixOmissions(),report.comparisonOnlyIndexReferences());
            }
            if(extension!=null && extension.business() && alternatives.choices().size()==1){
                var sql=alternatives.choices().getFirst().sql();
                if(extension.expanded()){
                    if(!parsed.physicalTables().equals(extension.parseGenerated(sql).physicalTables()))throw SelectGuard.unsupported();
                    issuedOn=c;
                }
                issuedBusinessSql=statement(sql);
            }
            return new AutomaticAnalysis(new PlannedAnalysis(report,json,md.warnings().size()),alternatives);
        }
        public PlannedAnalysis inspect(Connection c) throws SQLException{
            return inspect(c,null);
        }
        public synchronized PlannedAnalysis inspect(Connection c,List<IndexEvidence> evidence)throws SQLException{
            issuedBusinessSql=null;issuedOn=null;
            return analyzeWithPlan(c,parsed,options,evidence);
        }
    }
    public PreparedAnalysis prepareAutomatic(String sql,AnalyzeOptions options,AutomaticShape.Kind family){
        if(family==AutomaticShape.Kind.rows)return prepareAnalysis(sql,options);
        var shape=AutomaticShape.parse(family,sql);
        return new PreparedAnalysis(shape.query(),options,shape);
    }
    public PreparedAnalysis prepareAnalysis(String sql){return prepareAnalysis(sql,AnalyzeOptions.DEFAULT);}
    public PreparedAnalysis prepareAnalysis(String sql,AnalyzeOptions options){return new PreparedAnalysis(SelectGuard.parseForAnalysis(sql),options);}

    /** Lazy creation lets a CLI reject SQL before connecting; this overload owns the new connection. */
    @FunctionalInterface public interface OpenConnection { Connection open() throws SQLException; }
    public AnalysisReport analyzeOwned(OpenConnection factory,String sql,AnalyzeOptions options) throws SQLException {
        var parsed=SelectGuard.parseForAnalysis(sql);
        try(var c=factory.open()) {return analyze(c,parsed,options);}
    }
    /** Caller owns the stable read-only isolated snapshot. Never runs the proposed query/write or changes connection state. */
    public SampledIndexes sampleOnIsolatedSnapshot(Connection c,String sql,boolean mutation,AnalyzeOptions options,int limit,double threshold)throws SQLException{
        return sampleOnIsolatedSnapshot(c,sql,mutation,options,limit,threshold,false);
    }
    public SampledIndexes sampleOnIsolatedSnapshot(Connection c,String sql,boolean mutation,AnalyzeOptions options,int limit,double threshold,boolean fixedUnique)throws SQLException{
        return sampleOnIsolatedSnapshot(c,sql,mutation,options,limit,threshold,fixedUnique,SampledIndexes.RowGuard.NONE);
    }
    /** Optionally check for a row beyond the bounded snapshot before starting COUNT(DISTINCT). */
    public SampledIndexes sampleOnIsolatedSnapshot(Connection c,String sql,boolean mutation,AnalyzeOptions options,int limit,double threshold,boolean fixedUnique,SampledIndexes.RowGuard guardRows)throws SQLException{
        var branches=mutation?MutationIndexSources.blocks(sql,true):SelectGuard.parseForIndexHints(sql,true);
        return IndexSampler.onSnapshot(Objects.requireNonNull(c),branches,readTables(branches),options,limit,threshold,fixedUnique,Objects.requireNonNull(guardRows));
    }
    /** Explicitly measure a bounded isolated copy; never execute the input statement or a candidate. */
    public SampledIndexes sampleIndexCandidates(VerificationConnectionFactory isolated,String sql,AnalyzeOptions options,
                                                int maxRowsPerTable,double minDistinctPercent)throws SQLException{
        var branches=SelectGuard.parseForIndexHints(sql,true);
        return sampleSources(isolated,branches,options,maxRowsPerTable,minDistinctPercent);
    }
    /** Sample only the bound read sources of a supported write in the isolated fixture. */
    public SampledIndexes sampleMutationIndexCandidates(VerificationConnectionFactory isolated,String sql,AnalyzeOptions options,
                                                        int maxRowsPerTable,double minDistinctPercent)throws SQLException{
        var branches=MutationIndexSources.blocks(sql,true);
        return sampleSources(isolated,branches,options,maxRowsPerTable,minDistinctPercent);
    }
    private static SampledIndexes sampleSources(VerificationConnectionFactory isolated,List<ParsedQuery> branches,AnalyzeOptions options,
                                                int maxRowsPerTable,double minDistinctPercent)throws SQLException{
        return IndexSampler.review(Objects.requireNonNull(isolated),branches,readTables(branches),Objects.requireNonNull(options),
                maxRowsPerTable,minDistinctPercent);
    }
    public RuntimeAnalysis explainAnalyze(VerificationConnectionFactory factory,String sql,VerifyOptions options) throws SQLException {
        var parsed=SelectGuard.parseOnline(sql);
        Objects.requireNonNull(options);
        return RuntimeVerifier.verify(factory,parsed,options);
    }
    public String explain(Connection borrowed,String sql) throws SQLException {
        return ExplainReader.read(borrowed,SelectGuard.parseOnline(sql));
    }
    private AnalysisReport analyze(Connection c,ParsedQuery q,AnalyzeOptions options) throws SQLException {
        Objects.requireNonNull(options);
        return analyzeWithPlan(c,q,options,null).report();
    }
    private PlannedAnalysis analyzeWithPlan(Connection c,ParsedQuery q,AnalyzeOptions options,List<IndexEvidence> evidence)throws SQLException{
        String json=ExplainReader.read(c,q);
        var plan=parseExplain(json);
        var metadata=MetadataReader.read(c,q.physicalTables(),evidence!=null || q.ast().getGroupBy()!=null);
        return new PlannedAnalysis(assess(q,plan,options,metadata,evidence).report(),json,metadata.warnings().size());
    }
    record Assessment(AnalysisReport report,SqlRules.Matches matches){}
    static AnalysisReport report(ParsedQuery q,ExplainPlan plan,AnalyzeOptions options,MetadataReader metadata){
        return assess(q,plan,options,metadata).report();
    }
    static Assessment assess(ParsedQuery q,ExplainPlan plan,AnalyzeOptions options,MetadataReader metadata){
        return assess(q,plan,options,metadata,null);
    }
    private static Assessment assess(ParsedQuery q,ExplainPlan plan,AnalyzeOptions options,MetadataReader metadata,List<IndexEvidence> evidence){
        var facts=ColumnResolver.resolve(q,metadata.columns());
        var findings=new ArrayList<>(StaticRules.run(plan,options,facts.blockCount()==1?q:null));
        var matches=SqlRules.run(q,facts,options,metadata);
        findings.addAll(matches.findings());
        if(facts.blockCount()==1 && !metadata.definitions().isEmpty() && (evidence==null || q.ast().getGroupBy()!=null))
            findings.addAll(GroupAliasReview.review(q,metadata.definitions()::get));
        var warnings=new ArrayList<>(metadata.warnings());
        var candidates=new ArrayList<>(SqlRewriter.candidates(q,facts.blockCount(),matches.ranges(),metadata,warnings));
        for(var m:matches.orToIn())m.candidate(q,metadata,warnings).ifPresent(candidates::add);
        var advisor=IndexAdvisor.prepare(facts,metadata,options,evidence!=null);
        var physical=advisor.candidates(options,Map.of(),0,evidence);
        return new Assessment(new AnalysisReport(findings,physical,candidates,warnings,advisor.omissions(),advisor.fixedReferences(options,physical)),matches);
    }
}
