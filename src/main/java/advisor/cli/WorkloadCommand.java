package advisor.cli;

import advisor.workload.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.channels.Channels;
import picocli.CommandLine.*;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.Callable;

@Command(name="workload",mixinStandardHelpOptions=true,description="按导入报告中的累计耗时排序并逐条审核；默认无 JDBC。")
final class WorkloadCommand implements Callable<Integer>{
    @Option(names="--control-facts",description="显示固定控制语句的意图和位置，不执行。") boolean controlFacts;
    @Option(names="--auto-shape",description="仅限自动 compare：rows/group/join/semi/page/join3/self/outer/exists/group2/page2/joinKeys/semiKeys/groupFilter/orKeys/yearCount") advisor.core.AutomaticShape.Kind family;
    @Option(names="--auto-optimize",description="自动选择受限 SQL 候选；仅 compare 在隔离只读库实测。") boolean automatic;
    @Option(names="--replay-file",description="自动 compare：每个入选模板另给一条独立授权样本，最多前五组。") Path replayFile;
    @Option(names="--digest",required=true) Path input;
    @Option(names="--top",defaultValue="10") int top;
    @Option(names="--format",defaultValue="text") Main.Format format;
    @Option(names="--max-fingerprint-bytes") Integer fingerprintLimit;
    @Option(names="--soar-config",description="固定版选项名称的只读 JSON 审核策略。") Path config;
    @Option(names="--soar-offline-adapter",description="可信本地固定版无库诊断程序的绝对路径；按上游默认配置独立报告。") Path soarAdapter;
    @Option(names="--upstream-rewrite",description="独立调用固定 SOAR 单条改写规则；只预览，不执行。") String upstreamRewrite;
    enum Mode {offline,analyze,compare}
    @Option(names="--mode",defaultValue="offline") Mode mode;
    @Option(names="--target-profile") Path profile;
    @Option(names="--password-stdin") boolean passwordStdin;
    @Option(names="--isolated-readonly") boolean isolated;
    @Option(names="--include-sql") boolean include;
    @Option(names="--private-report") Path privatePath;
    @Option(names="--soar-rule-policy",description="按固定版 SOAR 过滤和合并诊断，保留被抑制证据。") boolean soarPolicy;
    @Option(names="--soar-ignore-rules",split=",",description="替换固定版默认忽略列表 COL.011；支持编号前缀。") java.util.List<String> ignored;
    @Option(names="--client-delimiter",description="离线客户端命令审核及 delimiter 预览的终止符，不拆分 SQL，不进入 JDBC。") String clientDelimiter;
    @Option(names="--soar-rewrite",split=",",description="按固定版注册顺序生成指定规则的离线预览。") java.util.List<String> rewrites=java.util.List.of();
    @Option(names="--accept-soar-semantics",split=",",description="逐项确认可能改变行为的预览；不会执行。") java.util.List<String> consent=java.util.List.of();
    @Option(names="--ordered-ddl",description="独立有序的 DDL 字符串 JSON 数组；不使用摘要排名推断顺序。") Path orderedDdl;
    @Option(names="--ordered-scratch-mysql",description="仅对有序 DDL 在新建的无网络临时 Docker 容器中实测建表错误；指定 8.0.20 或 8.0.44。") String scratchVersion;
    @Option(names="--independent-ddl-targets",description="确认各表无跨表迁移依赖；仅离线按表预览 mergealter。") boolean independentDdlTargets;
    @Option(names="--ordered-index-probe",description="对有序 DDL 的指定检查点，用 JSON 中的 SELECT 审核投影索引；不执行查询。") Path orderedProbe;
    @Option(names="--index-summary",description="analyze：与 --soar-index-advice 合用，按累计耗时归并跨模板物理索引需求，不执行 DDL。") boolean indexSummary;
    @Option(names="--soar-index-advice",description="显示读侧索引提示；analyze 对准入的查询另给持久表 DDL 预览。") boolean indexAdvice;
    @Option(names="--soar-explain",description="在准入的 analyze 查询上采集普通 TRADITIONAL 计划及固定版解读。") boolean traditional;
    @Option(names="--soar-trace",description="仅在专用 analyze 会话捕获普通 EXPLAIN 的优化器 trace。") boolean trace;
    @Option(names="--soar-profile",description="仅分析 compare 已准入并原本就运行的原 SQL 预热轮，不增加业务 SQL 调用。") boolean profiling;
    @Option(names="--soar-index-fixed-over-budget",description="仅在确认超过 max-total-rows 时采用固定版 50% 排名假设，不作为实测值。") boolean fixedOverBudget;
    @Option(names="--soar-index-fixed-unique",description="显式使用固定版可空单列唯一键散粒度假设；非测量值，仅配合隔离索引采样。") boolean fixedUnique;
    @Option(names="--soar-index-sample-rows",description="显式隔离库索引采样，每表 1–4096 行。") Integer maxSampleRows;
    @Option(names="--soar-index-min-percent") Double minDistinctPercent;
    @Option(names="--soar-schema-index-page",description="独立审核当前隔离 schema 中的一页已有索引，每页 1–32 表。") Integer indexPage;
    @Option(names="--soar-schema-index-after",description="上一页返回的 nextAfter 表名。") String indexAfter;
    @Option(names="--reviewed-index-drop",description="已人工复核外键、提示和 DDL 影响的 表:旧索引:保留索引；只预览。") String reviewedDrop;
    private final PrintWriter out,err;
    private final Reader in;private final Main.Connector connector;
    @Option(names="--direct-groupbyconst",description="仅离线展示固定版未注册的删除常量分组函数；可能改变结果。") boolean directGroup;
    WorkloadCommand(Reader in,PrintWriter out,PrintWriter err,Main.Connector connector){this.in=in;this.out=out;this.err=err;this.connector=connector;}
    public Integer call() throws Exception{
        if(indexSummary && (mode!=Mode.analyze || !indexAdvice || replayFile!=null || automatic || orderedDdl!=null ||
                indexPage!=null || maxSampleRows!=null || trace || profiling || traditional || soarAdapter!=null ||
                !rewrites.isEmpty() || directGroup || controlFacts)){
            err.println("--index-summary 仅用于 --mode analyze --soar-index-advice，不与采样、改写或其他独立模式组合。");
            return 2;
        }
        if(replayFile!=null && (family==null || !Set.of("join3","self","outer","group2","page2").contains(family.name())
                || soarAdapter!=null || controlFacts || soarPolicy)){
            err.println("--replay-file 仅用于显式自动双样本比较，需支持的 --auto-shape。");return 2;
        }
        if(family!=null && (!automatic || mode!=Mode.compare)){
            err.println("--auto-shape 仅用于 --mode compare --auto-optimize");return 2;
        }
        if(automatic && (!rewrites.isEmpty() || !consent.isEmpty() || upstreamRewrite!=null || directGroup
                || orderedDdl!=null || profiling || traditional || trace || maxSampleRows!=null || indexPage!=null || indexAdvice)){
            err.println("--auto-optimize 不与显式改写、独立审核、研究性采样及可选会话观测组合。");return 2;
        }
        if(family!=null && family.expanded() && top>10){err.println("此自动形态要求 --top ≤ 10");return 2;}
        if(top<1||top>100){err.println("--top 必须在 1–100 之间");return 2;}
        if(soarAdapter!=null && (!soarAdapter.isAbsolute() || !Files.isRegularFile(soarAdapter) || !Files.isExecutable(soarAdapter))){
            err.println("--soar-offline-adapter 需要可信的可执行文件绝对路径");return 2;
        }
        if(upstreamRewrite!=null && (soarAdapter==null || !upstreamRewrite.matches("[a-z]{1,32}"))){
            err.println("--upstream-rewrite 需要 --soar-offline-adapter 和单个规则名");return 2;
        }
        WorkloadSettings settings;
        try{settings=WorkloadSettings.read(config,fingerprintLimit).withFixedIndexPolicy(soarPolicy);}catch(IOException|IllegalArgumentException invalid){err.println("无效的审核配置：请检查字段名、类型、范围及重复阈值。");return 2;}
        var configuredIgnores=ignored!=null?ignored:settings.ignoreRules();
        if(configuredIgnores!=null&&!soarPolicy){err.println("ignore-rules 需要 --soar-rule-policy");return 2;}
        var prefixes=configuredIgnores!=null?configuredIgnores:java.util.List.of("COL.011");
        boolean online=mode!=Mode.offline;
        if(scratchVersion!=null&&(online||orderedDdl==null||!ScratchDdl.VERSIONS.contains(scratchVersion))){
            err.println("--ordered-scratch-mysql 仅接受独立有序 DDL、无在线目标和固定 MySQL 版本。");return 2;
        }
        if(directGroup&&online){err.println("--direct-groupbyconst 仅用于离线兼容预览。");return 2;}
        if((traditional||trace)&&mode!=Mode.analyze){err.println("--soar-explain/--soar-trace 需要 --mode analyze；不执行 EXPLAIN ANALYZE。");return 2;}
        if(profiling&&mode!=Mode.compare){err.println("--soar-profile 需要显式 --mode compare");return 2;}
        WorkloadSchemaIndexes schemaReview=null;
        if(indexPage!=null||indexAfter!=null||reviewedDrop!=null){
            if(mode!=Mode.analyze||indexPage==null){err.println("已有索引审核要求 analyze 和显式分页大小");return 2;}
            try{schemaReview=new WorkloadSchemaIndexes(indexPage,indexAfter,reviewedDrop);}catch(IllegalArgumentException bad){err.println(bad.getMessage());return 2;}
        }
        WorkloadSampling sampling=null;
        if(settings.minCardinality()!=null && minDistinctPercent!=null){
            err.println("min-cardinality 和 --soar-index-min-percent 不能重复指定。");return 2;
        }
        Double minimum=minDistinctPercent!=null?minDistinctPercent:settings.minCardinality();
        if(maxSampleRows!=null||minimum!=null||settings.samplingCap()!=null||fixedUnique||fixedOverBudget){
            if(mode!=Mode.analyze||maxSampleRows==null){err.println("索引采样要求 analyze 和显式每表行数上限。");return 2;}
            if(fixedOverBudget && (settings.samplingCap()==null || settings.samplingCap().signum()==0 ||
                    settings.samplingCap().compareTo(java.math.BigInteger.valueOf(maxSampleRows))>0)){
                err.println("--soar-index-fixed-over-budget 要求 1 ≤ max-total-rows ≤ --soar-index-sample-rows。");return 2;
            }
            try{sampling=new WorkloadSampling(maxSampleRows,minimum==null?0:minimum,fixedUnique,fixedOverBudget);}catch(IllegalArgumentException bad){err.println("无效的采样上限或散粒度百分比。");return 2;}
            indexAdvice=true;
        }
        WorkloadRewrites engine;
        boolean merge=rewrites.contains("mergealter"),acceptMerge=consent.contains("mergealter");
        if(independentDdlTargets && (online||scratchVersion!=null||!merge||!acceptMerge||orderedDdl==null)){
            err.println("--independent-ddl-targets 需要离线有序 DDL 和 mergealter 的显式语义确认，不能与临时库执行组合。");return 2;
        }
        if(acceptMerge&&!merge){err.println("mergealter 确认必须对应已选规则");return 2;}
        var single=rewrites.stream().filter(s->!s.equals("mergealter")).toList();
        if(clientDelimiter!=null&&online){err.println("--client-delimiter 仅支持离线审核或预览");return 2;}
        try{engine=new WorkloadRewrites(single,consent.stream().filter(s->!s.equals("mergealter")).toList(),clientDelimiter==null?";":clientDelimiter);}catch(IllegalArgumentException bad){err.println(bad.getMessage());return 2;}
        if(merge&&engine.offlineOnlyPreview()){err.println("独立语义预览不能和有序 DDL 改写组合。");return 2;}
        if(online&&engine.offlineOnlyPreview()){err.println("未证明等价的固定版预览仅允许离线使用。");return 2;}
        if(mode==Mode.compare&&merge){err.println("mergealter 是有序 DDL 预览，不进入 SELECT 的结果比较。");return 2;}
        if(online!=(profile!=null) || online!=passwordStdin || online!=isolated || include!=(privatePath!=null) || include&&!online&&rewrites.isEmpty()&&!directGroup&&upstreamRewrite==null){
            err.println("在线模式需要 --target-profile、--password-stdin 和 --isolated-readonly；完整 SQL 只写入指定的新私有报告。");return 2;
        }
        PtDigestReader.Digest digest;
        try(var stream=Files.newInputStream(input)){digest=PtDigestReader.read(stream);}
        catch(IOException e){err.println(e.getMessage()!=null && e.getMessage().startsWith("无效的 pt-query-digest")?e.getMessage():"无法读取指定报告");return 2;}
        var ranking=WorkloadRanking.top(digest,top);var json=new ObjectMapper();
        ObjectNode result=replayFile!=null?json.createObjectNode():json.valueToTree(new WorkloadAnalyzer(settings.limits(),settings.ddl(),settings.blacklist(),soarPolicy,clientDelimiter==null?";":clientDelimiter).offline(ranking));
        result.put("selectedCount",ranking.rows().size()).put("sourceFormat","pt-query-digest JSON (fingerprint)");
        var classIndex=new java.util.HashMap<String,Integer>();
        for(int i=0;i<digest.classes().size();i++)classIndex.put(digest.classes().get(i).checksum(),i);
        ReplayInput replay=null;
        if(replayFile!=null){
            try{replay=ReplayInput.read(replayFile,classIndex.keySet());}
            catch(IOException|IllegalArgumentException bad){err.println("无效的双样本回放文件");return 2;}
        }
        int exit=0;
        if(replay==null)for(int i=0;i<ranking.rows().size();i++){
            var row=ranking.rows().get(i).template();ObjectNode item=(ObjectNode)result.path("items").get(i);
            if(indexAdvice){
                if(excluded(item))item.putObject("indexAdvice").put("reasonCode",item.at("/diagnosis/reasonCode").asText());
                else WorkloadIndexAdvice.offline(item,row.sample(),settings,soarPolicy);
            }
            if(controlFacts && !excluded(item) && row.sample()!=null && row.sample().length()<10000)
                WorkloadAnalyzer.control(row.sample()).ifPresent(c->item.set("control",json.valueToTree(c)));
            item.put("sourceClassPath","$.classes["+classIndex.get(row.checksum())+"]");
            item.put("sampleSource",row.sample()==null?"NONE":"example.query");
            item.put("firstSeen",row.firstSeen());item.put("lastSeen",row.lastSeen());
        }
        if(orderedProbe!=null && orderedDdl==null){err.println("--ordered-index-probe 需要 --ordered-ddl");return 2;}
        if(orderedDdl!=null||merge){
            boolean skipScratch=scratchVersion!=null&&soarPolicy&&SoarRulePolicy.ignored("IDX.",prefixes);
            try{
                var ddl=WorkloadOrderedDdl.review(orderedDdl,merge,acceptMerge,include,orderedProbe,settings.index(),skipScratch?null:scratchVersion,independentDdlTargets,soarPolicy);
                if(soarPolicy)SoarRulePolicy.apply(ddl,prefixes);
                if(skipScratch)ddl.putObject("scratchBuild").put("reasonCode","UPSTREAM_INDEX_STAGE_DISABLED").put("executed",false);
                result.set("orderedDdl",ddl);
                if(scratchVersion!=null){var probe=result.at("/orderedDdl/scratchBuild");String why=probe.path("reasonCode").asText();
                    if(!Set.of("UPSTREAM_INDEX_STAGE_DISABLED","SCRATCH_BATCH_COMPLETED","STOPPED_ON_SERVER_ERROR","SCRATCH_DDL_NOT_ADMITTED","SCRATCH_BATCH_SIZE_NOT_ADMITTED").contains(why)||
                            probe.has("cleanup")&&!probe.path("cleanup").asText().equals("REMOVED"))exit=1;}}
            catch(advisor.core.OrderedDdlReview.UnsupportedStatement unsupported){
                int index=unsupported.statementIndex();
                String message="有序 DDL 无效：第 "+(index+1)+" 条不在本地有序审核支持范围内；整批未生成改写。";
                if(format==Main.Format.json)err.println(json.createObjectNode().put("reasonCode","ORDERED_STATEMENT_UNSUPPORTED")
                        .put("source","ordered-ddl").put("statementIndex",index).put("executed",false).put("message",message));
                else err.println(message);
                return 2;
            }
            catch(IOException|IllegalArgumentException|net.sf.jsqlparser.parser.TokenMgrException bad){
                err.println("有序 DDL 无效：需要 1–128 条受支持的单条 DDL，且每条需保留原始顺序；检查点需包含有效的 afterStatement 和 query。");return 2;
            }
        }
        final WorkloadTarget target;
        final String password;
        if(online){
            try{target=WorkloadTarget.read(profile);}catch(IOException|IllegalArgumentException invalid){err.println("目标配置或样本证明无效");return 2;}
            password=new BufferedReader(in).readLine();if(password==null){err.println("未读到连接密码");return 2;}
        }else{target=null;password=null;}
        try(var channel=include?Files.newByteChannel(privatePath,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))):null){
            if(replay!=null){
                exit=WorkloadOnline.replay(result,ranking,target,()->connector.open(target.url(),target.user(),password),
                        include,settings,family,replay);
                result.put("mode","compare").put("importedCount",ranking.importedCount());
                AutomaticReport.finishReplay(result,digest);
                if(include)try(var writer=Channels.newWriter(channel,StandardCharsets.UTF_8)){json.writeValue(writer,result);}
                var view=AutomaticReport.publicBatch(result);
                if(format==Main.Format.json)out.println(json.writeValueAsString(view));
                else AutomaticReport.printReplay(view,out);
                return exit;
            }
            if(online){
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(120);
                var summary=indexSummary?new WorkloadIndexSummary(target.url().substring(target.url().lastIndexOf('/')+1)):null;
                exit=WorkloadOnline.run(result,ranking,target,()->connector.open(target.url(),target.user(),password),mode==Mode.compare,include,end,single.isEmpty()?null:engine,indexAdvice,settings,traditional,trace,profiling,sampling,soarPolicy,automatic,family==null?advisor.core.AutomaticShape.Kind.rows:family,summary);
                if(summary!=null)result.set("indexSummary",summary.report(digest,ranking));
                if(schemaReview!=null)exit=Math.max(exit,schemaReview.run(result,target,()->connector.open(target.url(),target.user(),password),end));
            }else if(!single.isEmpty()){
                for(int i=0;i<ranking.rows().size();i++)if(!excluded(result.path("items").get(i)))engine.preview((ObjectNode)result.path("items").get(i),ranking.rows().get(i).template().sample(),include,null);
            }
            if(directGroup)for(int i=0;i<ranking.rows().size();i++){
                var item=(ObjectNode)result.path("items").get(i);if(excluded(item))continue;
                var probe=item.putObject("directGroupByConst").put("executable",false);
                var sql=ranking.rows().get(i).template().sample();
                if(sql==null||sql.codePointCount(0,sql.length())>=10000){probe.put("reasonCode",sql==null?"NO_SAMPLE":"POSSIBLY_TRUNCATED");continue;}
                try{
                    var preview=advisor.core.DirectGroupByConst.preview(sql);
                    if(preview.isEmpty()){probe.put("reasonCode","NO_LITERAL_ONLY_GROUP");continue;}
                    var c=preview.get();probe.put("reasonCode",c.status()).put("maskedSql",WorkloadOnline.masked(c.candidateSql()));
                    probe.set("preconditions",json.valueToTree(c.preconditions()));
                    var spans=probe.putArray("locations");for(var e:c.evidence())spans.addObject().put("start",e.span().start()).put("end",e.span().end());
                    if(include)item.withObjectProperty("_private").put("directGroupByConstSql",c.candidateSql());
                }catch(IllegalArgumentException|net.sf.jsqlparser.parser.TokenMgrException bad){probe.put("reasonCode","UNSUPPORTED_DIRECT_INPUT");}
            }
            if(soarAdapter!=null){
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
                for(int i=0;i<ranking.rows().size();i++){
                    var item=(ObjectNode)result.path("items").get(i);
                    var stage=excluded(item)?SoarAdapter.status("BLACKLISTED"):
                            SoarAdapter.audit(soarAdapter,ranking.rows().get(i).template().sample(),deadline);
                    item.set("upstreamStaticDiagnosis",stage);
                    if(upstreamRewrite!=null){
                        var preview=excluded(item)?SoarAdapter.status("BLACKLISTED"):
                                SoarAdapter.invoke(soarAdapter,ranking.rows().get(i).template().sample(),deadline,upstreamRewrite);
                        var raw=preview.remove("candidate");
                        if(include && raw!=null)item.withObjectProperty("_private").set("upstreamCandidateSql",raw);
                        item.set("upstreamRewritePreview",preview.put("rule",upstreamRewrite).put("executed",false));
                        if(Set.of("TIMEOUT","INTERRUPTED","PROCESS_FAILED","INVALID_RESPONSE","ENGINE_ERROR","UNKNOWN_RULE","OUTPUT_LIMIT")
                                .contains(preview.path("status").asText()))exit=Math.max(exit,1);
                    }
                    if(Set.of("TIMEOUT","INTERRUPTED","PROCESS_FAILED","INVALID_RESPONSE","ENGINE_ERROR").contains(stage.path("status").asText()))
                        exit=Math.max(exit,1);
                }
            }
            applyPolicy(result,ranking,prefixes);
            if(automatic)AutomaticReport.finish(result,digest,family!=null && family.business());
            if(include){
                annotateCounts(result);
                try(var writer=Channels.newWriter(channel,StandardCharsets.UTF_8)){json.writeValue(writer,result);}
                if(result.get("orderedDdl") instanceof ObjectNode ddl)ddl.remove("_private");
                result.path("items").forEach(n->((ObjectNode)n).remove("_private"));
            }
        }catch(FileAlreadyExistsException exists){err.println("私有报告已存在，不覆盖");return 2;}
        annotateCounts(result);
        var view=AutomaticComparison.restricted(family)?AutomaticReport.publicBatch(result):result;
        if(format==Main.Format.json)out.println(json.writeValueAsString(view));
        else print(view,out);
        return exit;
    }
    static boolean excluded(JsonNode item){return item.at("/diagnosis/reasonCode").asText().startsWith("BLACKLISTED_");}
    private void applyPolicy(ObjectNode result,WorkloadRanking.Ranking ranking,java.util.List<String> prefixes){
        if(!soarPolicy)return;
        result.put("rulePolicy","SOAR-c12ae96");
        var items=result.withArray("items");
        for(int i=0;i<items.size();i++){
            var item=(ObjectNode)items.get(i);var sql=ranking.rows().get(i).template().sample();
            if(!excluded(item)&&sql!=null&&sql.codePointCount(0,sql.length())<10000)SoarLiteralPolicy.prepare(item,sql);
            SoarRulePolicy.apply(item,prefixes);
            if(item.path("findings").isEmpty() && "COMPLETED".equals(item.at("/diagnosis/status").asText())
                    && Set.of("NO_STATIC_FINDING","FINDINGS_SUPPRESSED").contains(item.at("/diagnosis/reasonCode").asText()))
                item.put("fixedNoFindingDisplay",prefixes.contains("OK")||SoarRulePolicy.ignored("OK",prefixes)?"OMITTED":"OK");
        }
    }
    static void annotateCounts(ObjectNode report){
        var items=report.withArray("items");int diagnosed=0,candidate=0,compared=0,measured=0;
        for(var item:items){
            if(!item.path("findings").isEmpty())diagnosed++;
            if(!item.path("candidates").isEmpty())candidate++;
            if(item.at("/measurement/equalResults").isBoolean() ||
                    item.at("/optimization/candidates").findValues("equalResults").stream().anyMatch(JsonNode::isBoolean))compared++;
            if("MEASURED".equals(item.at("/verification/reasonCode").asText()))measured++;
        }
        report.putObject("coverage").put("selectedDenominator",items.size()).put("withFinding",diagnosed)
                .put("withCandidate",candidate).put("resultCompared",compared).put("equalWithCompleteCounters",measured);
    }
    static void print(JsonNode r,PrintWriter out){
        out.printf("已导入 %d 类，按累计耗时列前 %d；占比分母 %s 秒（%s）。%n",r.path("importedCount").asInt(),r.path("items").size(),
                r.path("denominatorSeconds").asText(),"REPORT".equals(r.path("denominatorScope").asText())?"报告总量":"已导入类之和");
        if(r.has("indexSummary")){
            var summary=r.get("indexSummary");
            var union=summary.path("needsTestCoverage");
            out.printf("待验证索引涉及 %s/%s 个模板，累计 %s/%s 秒（模板去重，非节省时间；未执行 DDL）。%n",
                    union.path("templates"),summary.path("importedTemplates"),union.path("seconds"),summary.path("importedSeconds"));
            for(var group:summary.path("groups"))
                out.printf("  %s [%s] 待验证 %s 次，%s 秒 %s 来源 %s%n",group.path("id").asText(),group.path("status").asText(),
                        group.path("calls"),group.path("totalSeconds"),group.path("relation").asText(),group.path("sources"));
            for(var gap:summary.path("gaps"))out.printf("  %s [%s]%n",gap.path("checksum").asText(),gap.path("reasonCode").asText());
        }
        if(r.has("schemaIndexReview"))out.printf("已有索引审核（独立于排名）：%s%n",r.path("schemaIndexReview"));
        if(r.has("orderedDdl"))out.printf("有序 DDL（独立于排名）：%s%n",r.path("orderedDdl"));
        var coverage=r.path("coverage");
        if(coverage.isObject())out.printf("以入选 %d 条为分母：有诊断发现 %d，有候选 %d，完成结果比对 %d，一致且计数完整 %d。%n",
                coverage.path("selectedDenominator").asInt(),coverage.path("withFinding").asInt(),coverage.path("withCandidate").asInt(),
                coverage.path("resultCompared").asInt(),coverage.path("equalWithCompleteCounters").asInt());

        for(var item:r.path("items")){
            out.printf("#%d %s：%s 次，累计 %s 秒，平均 %s ms，占比 %s%%。%n",item.path("rank").asInt(),item.path("checksum").asText(),
                    item.path("calls").asText(),item.path("totalSeconds").asText(),item.path("meanMs").asText("未知"),item.path("sharePct").asText("未知"));
            if(item.has("control"))out.println("控制语句意图（未执行）："+item.get("control"));
            if(item.has("optimization"))AutomaticReport.print(item,out,false);
            if(item.path("fixedNoFindingDisplay").asText().equals("OK"))out.println("固定版无诊断显示：OK");
            for(String key:new String[]{"diagnosis","rewrite","verification"}){
                var s=item.path(key);
                out.printf("%s [%s] %s%n",key,s.path("reasonCode").asText(),s.path("explanation").asText());
                if(key.equals("diagnosis"))for(var f:item.path("findings"))
                    out.printf("  %s%s %s%s %s%n",f.path("code").asText(),f.has("severity")?" ["+f.path("severity").asText()+"]":"",f.path("message").asText(""),f.path("advice").asText(),f.path("locations"));
                if(key.equals("rewrite") && !item.has("optimization"))for(var c:item.path("candidates"))
                    out.printf("  %s（脱敏展示，不可直接执行）%n",c.path("maskedSql").asText());
            }
            if(item.has("upstreamRewritePreview"))out.println("SOAR 原始改写（未验证，未执行）："+item.path("upstreamRewritePreview"));
            if(item.has("upstreamStaticDiagnosis"))out.println("SOAR 原始静态诊断（默认规则，不代表真库验证）："+item.path("upstreamStaticDiagnosis"));
            if(item.has("directGroupByConst"))out.println("未注册分组函数（不执行）："+item.path("directGroupByConst"));
            for(var step:item.path("rewriteSteps"))out.printf("  改写 %s [%s] %s%n",step.path("rule").asText(),step.path("reasonCode").asText(),step.path("explanation").asText(""));
            for(var skipped:item.path("suppressedFindings"))out.printf("  已抑制 %s（%s）%n",skipped.at("/finding/code").asText(),skipped.path("reason").asText());
            if(item.has("indexAdvice"))out.println("离线索引提示："+item.path("indexAdvice"));
            if(item.has("indexSample"))out.println("隔离库索引采样："+item.path("indexSample"));
            if(item.has("catalogIndexAdvice"))out.println("持久表索引建议："+item.path("catalogIndexAdvice"));
            for(var omission:item.path("indexSuffixOmissions"))out.println("未追加分组或排序索引列："+omission);
            for(var index:item.path("indexSuggestions"))out.println("索引建议（非 SQL 改写，未执行）："+index);
            if(item.has("profiling"))out.println("原 SQL 预热阶段耗时："+item.path("profiling"));
            if(item.has("optimizerTrace"))out.println("优化器 trace："+item.path("optimizerTrace"));
            if(item.has("jsonPlanScreen"))out.println("JSON 计划筛查（估算）："+item.path("jsonPlanScreen"));
            if(item.has("traditionalPlan"))out.println("传统计划及筛查规则："+item.path("traditionalPlan"));
            if(!item.has("optimization") && item.has("originalPlan"))out.println("原计划："+item.get("originalPlan"));
            if(item.has("measurement")){
                var m=item.get("measurement");
                out.println(GroupedYearComparison.COUNTER_TEXT);
                for(String side:new String[]{"before","after"}){
                    var a=m.path(side);out.printf("  %s 计划 %s；实际检查 %s 行；服务端 %s ms（中位数）。%n",
                        side,a.path("accessPlan"),a.path("rowsExaminedMedian").asText("未知"),a.path("serverMsMedian").asText("未知"));
                    var counts=a.path("counters");
                    GroupedYearComparison.printCounters(out,counts.path("rowsExaminedSamples").asLong(),counts.path("serverMsSamples").asLong(),
                            m.path("measuredPairs").asInt(),counts.path("reasons").toString());
                }
                var delta=m.path("changeAfterMinusBefore");
                out.printf("  结果多重集%s；实测 %s 对。改写后减改写前：检查行数 %s 行（%s），服务端耗时 %s ms（%s）。%n",
                        m.path("equalResults").asBoolean()?"一致":"不一致",m.path("measuredPairs").asText(),
                        delta.path("rowsExamined").asText("未知"),percent(delta.path("rowsExaminedPct")),
                        delta.path("serverMs").asText("未知"),percent(delta.path("serverMsPct")));
            }
        }
        if(r.has("optimizationCoverage"))out.println("自动优化覆盖（导入范围，非节省比例）："+r.path("optimizationCoverage"));
    }
    private static String percent(JsonNode n){return n.isNumber()?n.asText()+"%":"比例未知";}
}
