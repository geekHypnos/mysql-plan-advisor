package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.util.TablesNamesFinder;

public final class MysqlAdvisor {
    private static final java.util.regex.Pattern CLIENT_COMMAND =
            java.util.regex.Pattern.compile("^(USE(?=\\s)|SHOW\\s+DATABASES\\b)",java.util.regex.Pattern.CASE_INSENSITIVE);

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
    public OfflineSqlCandidate removeDistinctStar(Connection borrowed,String sql) throws SQLException {return DistinctStar.remove(borrowed,sql);}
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
    /** Only conditions on the read side; never execute or EXPLAIN the supplied write. */
    public AnalysisReport reviewMutationComparisons(Connection borrowed,String sql){
        return boundComparisonReview(borrowed,MutationIndexSources.blocks(sql,true));
    }
    private static AnalysisReport boundComparisonReview(Connection borrowed,List<ParsedQuery> branches){
        var metadata=MetadataReader.forComparisons(Objects.requireNonNull(borrowed),readTables(branches));
        var facts=ColumnResolver.resolve(branches,metadata.columns());
        var defs=metadata.boundColumns(facts);
        var hits=new ArrayList<Finding>();
        for(var fact:facts.predicates())ComparisonReview.inspect(fact,defs,hits,ComparisonReview.Mode.LITERAL_FAMILIES);
        return new AnalysisReport(hits,List.of(),List.of(),metadata.warnings());
    }
    /** Keyset page within one exact schema (null: this connection's current database). Never reads table rows. */
    public SchemaIndexPage reviewSchemaIndexes(Connection borrowed,String schema,String afterTable,int maxTables)throws SQLException{
        return SchemaIndexReview.page(borrowed,schema,afterTable,maxTables);
    }
    /** Read the session's index names for a qualified candidate; return text only, never reserve or apply it. */
    public String previewAddIndex(Connection borrowed,IndexCandidate candidate,String preferredName)throws SQLException{
        return ExistingIndexReview.previewAdd(Objects.requireNonNull(borrowed),Objects.requireNonNull(candidate),preferredName);
    }
    /** Advisory only: query the current session's read-source definitions, never EXPLAIN or execute a write. */
    public AnalysisReport reviewMutationIndexes(Connection borrowed,String sql,AnalyzeOptions options){
        return boundIndexReview(borrowed,MutationIndexSources.blocks(sql,true),options);
    }
    /** Metadata-only review of the SELECT index grammar, including independent UNION branches. */
    public AnalysisReport reviewQueryIndexes(Connection borrowed,String sql,AnalyzeOptions options){
        return boundIndexReview(borrowed,SelectGuard.parseForIndexHints(sql,true),options);
    }
    private static AnalysisReport boundIndexReview(Connection borrowed,List<ParsedQuery> branches,AnalyzeOptions options){
        Objects.requireNonNull(borrowed);Objects.requireNonNull(options);
        if(options.maxIndexColumns()==0)return new AnalysisReport(List.of(),List.of(),List.of(),List.of("maxIndexColumns=0：未请求索引候选。"));
        var metadata=MetadataReader.read(borrowed,readTables(branches),false);
        var facts=ColumnResolver.resolve(branches,metadata.columns());
        return new AnalysisReport(List.of(),IndexAdvisor.suggest(facts,metadata,options),List.of(),metadata.warnings());
    }
    private static Set<String> readTables(List<ParsedQuery> branches){
        var tables=new TreeSet<String>();
        for(var branch:branches)tables.addAll(new TablesNamesFinder().getTables((Statement)branch.ast()));
        tables.removeIf("DUAL"::equalsIgnoreCase); // unqualified dummy FROM has no dictionary
        return tables;
    }
    public List<OfflineIndexHint> inspectMutationIndexHints(String sql){return OfflineIndexes.inspectMutation(sql);}
    public List<OfflineIndexHint> inspectIndexHints(String sql){return OfflineIndexes.inspect(sql);}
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
    public StatementRewriteSequence rewriteStatement(Connection borrowed,String sql,Set<StatementRewriteSequence.Rule> enabled){
        return StatementRewriteSequence.apply(Objects.requireNonNull(borrowed),sql,enabled,false);
    }
    public OfflineSqlCandidate removeTrueFilters(String sql){return ConstantFilter.remove(sql);}
    public OfflineSqlCandidate removePredicateParentheses(String sql){return PredicateParentheses.remove(sql);}
    public OfflineSqlCandidate pushHaving(String sql){return HavingRewrite.push(sql);}
    public OfflineSqlCandidate pushHaving(Connection borrowed,String sql){return HavingRewrite.push(Objects.requireNonNull(borrowed),sql);}
    public OfflineSqlCandidate rewriteUnorderedGroups(String sql,boolean acceptsUnordered){return UnorderedGroups.rewrite(sql,acceptsUnordered);}
    public OfflineSqlCandidate rewriteUnionAll(String sql,boolean duplicatesAccepted){return UnionAllRewriter.rewrite(sql,duplicatesAccepted);}
    public OfflineSqlCandidate normalizeIntegerWidths(String sql,boolean legacyWidthRequested){return IntegerWidths.normalize(sql,legacyWidthRequested);}
    public OfflineSqlCandidate resetCreateAutoIncrement(String sql,boolean acceptsNewSequence){return CreateOptionsRewrite.rewrite(sql,CreateOptionsRewrite.Option.AUTO_INCREMENT,acceptsNewSequence);}
    public OfflineSqlCandidate rewriteCreateEngine(String sql,boolean acceptsEngineChange){return CreateOptionsRewrite.rewrite(sql,CreateOptionsRewrite.Option.ENGINE,acceptsEngineChange);}
    public AlterMergeCandidate mergeAlter(String sql){return AlterMerger.merge(sql);}
    /** Explicitly accept a final same-schema rename of the single table; never executes DDL. */
    public AlterMergeCandidate mergeAlter(String sql,boolean acceptTerminalRename){return AlterMerger.merge(sql,acceptTerminalRename);}
    public List<AlterMergeCandidate> mergeAlterByTable(String sql,boolean independentTables){return AlterMerger.groups(sql,independentTables);}
    public List<Finding> reviewAlterLobCount(Connection borrowed,String sql){return reviewAlterLobCount(borrowed,sql,ReviewLimits.DEFAULT);}
    public List<Finding> reviewAlterLobCount(Connection borrowed,String sql,ReviewLimits limits){return AlterLobReview.inspect(borrowed,sql,limits.get(ReviewLimits.Limit.LOB_COLUMNS));}
    /** Prepared offline; implementations issue only SHOW CREATE TABLE for local target names. */
    @FunctionalInterface public interface PreparedMetadataAudit{List<Finding> inspect(Connection c);}
    public PreparedMetadataAudit prepareWorkloadMetadata(String sql){
        var lexer=net.sf.jsqlparser.parser.CCJSqlParserUtil.newParser(sql);
        return switch(lexer.getNextToken().image.toUpperCase(Locale.ROOT)){
            case "CREATE" -> prepareInheritedKey(sql);
            case "UPDATE" -> UpdateKeyReview.prepare(sql,true);
            case "ALTER" -> AlterLobReview.prepare(sql,ReviewLimits.DEFAULT.get(ReviewLimits.Limit.LOB_COLUMNS),true);
            default -> null;
        };
    }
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
    public List<Finding> reviewMutationSql(String sql,DdlReviewPolicy policy,ReviewLimits limits){
        Objects.requireNonNull(policy);
        int maxFingerprintBytes=limits.get(ReviewLimits.Limit.FINGERPRINT_BYTES);
        return FingerprintLength.append(ChainedComparison.review(sql,s->new MutationReview(s,policy,limits).inspect()),sql,maxFingerprintBytes);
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
    public List<Finding> reviewSql(String sql,ReviewLimits limits){
        int maxFingerprintBytes=limits.get(ReviewLimits.Limit.FINGERPRINT_BYTES);
        return FingerprintLength.append(ChainedComparison.review(sql,s->OfflineReview.review(s,limits)),sql,maxFingerprintBytes);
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
    public record PlannedAnalysis(AnalysisReport report,String originalPlanJson){}
    public final class PreparedAnalysis {
        private final ParsedQuery parsed;
        private PreparedAnalysis(ParsedQuery parsed){this.parsed=parsed;}
        public boolean hasQualifiedTable(){
            return new TablesNamesFinder<Void>().getTables((Statement)parsed.ast()).stream().anyMatch(t->t.contains("."));
        }
        public PlannedAnalysis inspect(Connection c) throws SQLException{return analyzeWithPlan(c,parsed,AnalyzeOptions.DEFAULT);}
    }
    public PreparedAnalysis prepareAnalysis(String sql){return new PreparedAnalysis(SelectGuard.parseForAnalysis(sql));}

    /** Lazy creation lets a CLI reject SQL before connecting; this overload owns the new connection. */
    @FunctionalInterface public interface OpenConnection { Connection open() throws SQLException; }
    public AnalysisReport analyzeOwned(OpenConnection factory,String sql,AnalyzeOptions options) throws SQLException {
        var parsed=SelectGuard.parseForAnalysis(sql);
        try(var c=factory.open()) {return analyze(c,parsed,options);}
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
        return analyzeWithPlan(c,q,options).report();
    }
    private PlannedAnalysis analyzeWithPlan(Connection c,ParsedQuery q,AnalyzeOptions options)throws SQLException{
        String json=ExplainReader.read(c,q);
        var plan=parseExplain(json);
        var metadata=MetadataReader.read(c,new TablesNamesFinder().getTables((Statement)q.ast()),q.ast().getGroupBy()!=null);
        return new PlannedAnalysis(report(q,plan,options,metadata),json);
    }
    static AnalysisReport report(ParsedQuery q,ExplainPlan plan,AnalyzeOptions options,MetadataReader metadata){
        var facts=ColumnResolver.resolve(q,metadata.columns());
        var findings=new ArrayList<>(StaticRules.run(plan,options,facts.blockCount()==1?q:null));
        var matches=SqlRules.run(q,facts,options,metadata);
        findings.addAll(matches.findings());
        if(facts.blockCount()==1 && !metadata.definitions().isEmpty())
            findings.addAll(GroupAliasReview.review(q,metadata.definitions()::get));
        var warnings=new ArrayList<>(metadata.warnings());
        var candidates=new ArrayList<>(SqlRewriter.candidates(q,facts.blockCount(),matches.ranges(),metadata,warnings));
        for(var m:matches.orToIn())m.candidate(q,metadata,warnings).ifPresent(candidates::add);
        return new AnalysisReport(findings,IndexAdvisor.suggest(facts,metadata,options),candidates,warnings);
    }
}
