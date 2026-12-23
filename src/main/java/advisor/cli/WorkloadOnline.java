package advisor.cli;

import advisor.core.*;
import advisor.workload.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Overlay evidence from one owned connection per admitted sample onto the offline decisions. */
final class WorkloadOnline {
    static final ObjectMapper JSON=new ObjectMapper();
    static ObjectNode stage(String status,String code,String detail){
        return JSON.createObjectNode().put("status",status).put("reasonCode",code).put("explanation",detail);
    }
    static final class TargetRejected extends SQLException{
        final String code;
        TargetRejected(String code,String message){super(message);this.code=code;}
    }
    private static TargetRejected permissions(){return new TargetRejected("TARGET_NOT_READ_ONLY","隔离账号必须具有直接 SELECT 权限且只具备允许的只读权限；未提交代表 SQL。");}
    static void target(Connection c,WorkloadTarget t)throws SQLException{
        try(var s=c.createStatement()){
            s.setQueryTimeout(5);
            try(var r=s.executeQuery("SELECT DATABASE(), CURRENT_USER()")){
                if(!r.next() || !t.url().substring(t.url().lastIndexOf('/')+1).equals(r.getString(1)) || r.getString(2)==null || !r.getString(2).startsWith(t.user()+"@"))
                    throw new TargetRejected("TARGET_IDENTITY_MISMATCH","当前数据库或登录账号不符合独立目标配置；请核对隔离实例映射。");
            }
            try(var r=s.executeQuery("SHOW GRANTS FOR CURRENT_USER()")){
                boolean select=false;
                while(r.next()){
                    String grant=r.getString(1);
                    var m=java.util.regex.Pattern.compile("^GRANT ([A-Z ,]+) ON .+ TO .+$").matcher(grant);
                    if(!m.matches() || grant.endsWith("WITH GRANT OPTION"))throw permissions();
                    for(String privilege:m.group(1).split(", ")){
                        if(!Set.of("SELECT","SHOW VIEW","USAGE").contains(privilege))throw permissions();
                        select|=privilege.equals("SELECT");
                    }
                }
                if(!select)throw permissions();
            }
            s.execute("SET SESSION TRANSACTION READ ONLY");
            s.execute("SET SESSION max_execution_time=5000");
        }
    }
    static String masked(String sql){
        // Only for a candidate already validated by the local generators. Drop all
        // lexical trivia (including comments) and mask quoted or numeric literals.
        var p=net.sf.jsqlparser.parser.CCJSqlParserUtil.newParser(sql);var words=new StringJoiner(" ");
        for(var t=p.getNextToken();t.kind!=0;t=p.getNextToken()){
            String w=t.image;words.add(w.startsWith("'") || w.startsWith("\"") || Character.isDigit(w.charAt(0))?"?":w);
        }
        return words.toString();
    }
    static ArrayNode accesses(String json){
        return accesses(new MysqlAdvisor().parseExplain(json));
    }
    private static ArrayNode accesses(ExplainPlan plan){
        var a=JSON.createArrayNode();
        plan.tableAccesses().forEach(n->{
            var row=a.addObject().put("path",n.path());
            n.accessType().ifPresent(v->row.put("access",v));n.chosenKey().ifPresent(v->row.put("index",v));
            n.estimatedRows().ifPresent(v->row.put("estimatedRowsPerScan",v));
        });
        return a;
    }
    static ObjectNode diagnosis(ObjectNode base,MysqlAdvisor.PlannedAnalysis analysis,boolean include){
        return diagnosis(base,analysis,include,null);
    }
    static ObjectNode diagnosis(ObjectNode base,MysqlAdvisor.PlannedAnalysis analysis,boolean include,TraditionalPlan.Options screen){
        var item=base.deepCopy();var a=analysis.report();var hits=(ArrayNode)item.get("findings");
        for(var f:a.findings()){
            var h=hits.addObject().put("code",f.code()).put("advice",f.recommendation());
                                if(f.evidence().stream().anyMatch(e->e.metric().equals("duplicate_index_name")))
                                    h.put("reasonCode","EXISTING_INDEX_NAME").put("basis","CURRENT_PERSISTENT_TABLE")
                                        .put("upstreamLevel","L2").put("correspondingMysqlErrno",1061).put("executedDdl",false);
            // Only reviewed constant messages, not arbitrary echoes of a comparison operand.
            if(Set.of("FULL_TABLE_SCAN","INDEX_NOT_CHOSEN","LOW_FILTER_EFFICIENCY","FILESORT","TEMPORARY_TABLE",
                    "NON_SARGABLE_PREDICATE","LEADING_WILDCARD_LIKE","LARGE_OFFSET_PAGINATION").contains(f.code()))
                h.put("message",f.message());
            var loc=h.putArray("locations");
            for(var e:f.evidence()){
                var l=loc.addObject().put("source",e.path()==null?"example.query":"originalPlan").put("metric",e.metric());
                if(e.path()!=null)l.put("path",e.path());if(e.span()!=null)l.set("span",JSON.valueToTree(e.span()));
                if(e.value() instanceof Number || e.value() instanceof Boolean)l.set("value",JSON.valueToTree(e.value()));
            }
        }
        item.set("diagnosis",stage("COMPLETED","ESTIMATED_PLAN","已读取普通 EXPLAIN 和可用元数据；计划估算不等于实际扫描。"));
        var plan=new MysqlAdvisor().parseExplain(analysis.originalPlanJson());
        item.set("originalPlan",accesses(plan));
        if(screen!=null)WorkloadPlan.screenJson(item,plan,screen);
        var privateData=include?item.putObject("_private"):null;
        if(include)try{privateData.set("originalPlan",JSON.readTree(analysis.originalPlanJson()));}catch(Exception e){throw new IllegalStateException(e);}
        if(!a.indexSuffixOmissions().isEmpty())item.set("indexSuffixOmissions",JSON.valueToTree(a.indexSuffixOmissions()));
        item.set("indexSuggestions",JSON.valueToTree(a.indexCandidates()));
        var candidates=item.putArray("candidates");
        for(var k:a.rewriteCandidates()){
            var row=candidates.addObject().put("ruleCode",k.ruleCode()).put("maskedSql",masked(k.candidateSql())).put("executableDisplay",false);
            row.set("preconditions",JSON.valueToTree(k.preconditions()));row.set("span",JSON.valueToTree(k.sourceSpan()));
            if(include)privateData.withArray("candidateSql").add(k.candidateSql());
        }
        if(!candidates.isEmpty())item.set("rewrite",stage("COMPLETED","CANDIDATE_GENERATED","已生成候选，未由此证明等价或更快。"));
        else{
            String reason=a.warnings().stream().filter(w->w.contains(" 未生成：")).findFirst().orElse(null);
            if(reason==null)reason=a.findings().stream().filter(f->f.code().equals("NON_SARGABLE_PREDICATE"))
                    .map(Finding::recommendation).findFirst().orElse(null);
            item.set("rewrite",stage("NO_CANDIDATE",reason==null?"NO_REWRITE_MATCH":"PRECONDITION_NOT_MET",
                    reason==null?"现有改写规则未匹配；静态和计划诊断仍保留。":reason));
        }
        return item;
    }
    static ObjectNode measure(ObjectNode item,GroupedYearComparison.Report r,boolean include){
        item.set("verification",stage("COMPLETED",!r.equalResults()?"RESULT_MISMATCH":r.measuredSpeedup()==null?"INCOMPLETE_COUNTERS":"MEASURED",r.verdict()));
        var m=item.putObject("measurement").put("equalResults",r.equalResults()).put("resultGroups",r.groups())
                .put("measuredPairs",r.measuredPairs()).put("warmupPairs",r.warmupPairs()).put("pairOrder",r.pairOrder())
                .put("counterSource",r.counterSource()).put("counterScope",r.counterScope());
        m.set("metrics",JSON.valueToTree(r.metrics()));
        m.set("measuredSpeedup",JSON.valueToTree(r.measuredSpeedup()));
        var delta=m.putObject("changeAfterMinusBefore");
        difference(delta,"rowsExamined",r.original().medianRowsExamined(),r.optimized().medianRowsExamined());
        difference(delta,"serverMs",r.original().medianServerMs(),r.optimized().medianServerMs());
        for(var side:List.of(r.original(),r.optimized())){
            String key=side==r.original()?"before":"after";
            var out=m.putObject(key);out.set("accessPlan",JSON.valueToTree(side.accessPlan()));
            out.set("rowsExaminedMedian",JSON.valueToTree(side.medianRowsExamined()));out.set("serverMsMedian",JSON.valueToTree(side.medianServerMs()));
            out.set("rounds",JSON.valueToTree(side.measured()));
            out.set("counters",JSON.valueToTree(side.counters()));
            if(include)((ObjectNode)item.get("_private")).set(key+"FullPlan",JSON.valueToTree(side.fullPlan()));
        }
        return item;
    }
    private static void difference(ObjectNode node,String name,Double before,Double after){
        Double change=before==null||after==null?null:after-before;
        node.set(name,JSON.valueToTree(change));
        node.set(name+"Pct",JSON.valueToTree(change==null||before==0?null:100*change/before));
    }
    static int run(ObjectNode result,WorkloadRanking.Ranking ranking,WorkloadTarget profile,VerificationConnectionFactory factory,
                   boolean compare,boolean include,long end){
        return run(result,ranking,profile,factory,compare,include,end,null,false,WorkloadSettings.DEFAULT,false,false,false,null,false,false,AutomaticShape.Kind.rows,null);
    }
    static int run(ObjectNode result,WorkloadRanking.Ranking ranking,WorkloadTarget profile,VerificationConnectionFactory factory,
                   boolean compare,boolean include,long end,WorkloadRewrites rewrites,boolean indexAdvice,WorkloadSettings settings,boolean traditional,boolean trace,boolean profiling,WorkloadSampling sampling,boolean fixedPolicy,boolean automatic,AutomaticShape.Kind family,WorkloadIndexSummary summary){
        result.put("mode",compare?"compare":"analyze");var items=(ArrayNode)result.get("items");int exit=0;
        for(int i=0;i<items.size();i++){
            ObjectNode base=(ObjectNode)items.get(i);var t=ranking.rows().get(i).template();
            if(sampling!=null)base.putObject("indexSample").put("reasonCode","NO_ADMITTED_READ_SOURCE");
            if(profiling)base.putObject("profiling").put("upstreamCode","PRO.001").put("reasonCode","NO_ADMITTED_WARMUP");
            if(trace)base.putObject("optimizerTrace").put("reasonCode","NOT_ADMITTED");
            if(traditional)base.putObject("traditionalPlan").put("reasonCode","NOT_ADMITTED");
            if(WorkloadCommand.excluded(base))continue;
            if(end-System.nanoTime()<=0){skip(base,"BATCH_BUDGET_EXHAUSTED","整批时限已到，不再建立连接。");exit=1;continue;}
            var admission=profile.admit(t,!compare&&!automatic,indexAdvice,settings,rewrites,fixedPolicy,family);
            if(admission.rejection()!=null){var why=admission.rejection();skip(base,why.code(),why.message());
                if(why.detailCode()!=null)base.withObjectProperty("verification").put("detailCode",why.detailCode());
                // A rejected COUNT can still explain null extension offline. No
                // dictionary, SQL candidate or connection is authorized by this fallback.
                if(rewrites!=null && ((compare && Set.of("OFFLINE_AUDIT_ONLY","UNSUPPORTED_ONLINE_SHAPE").contains(why.code()))
                        || (rewrites.countOnly() && "UNSUPPORTED_ONLINE_SHAPE".equals(why.code()))))
                    rewrites.preview(base,t.sample(),include,null);
                continue;}
            String explicitSql=compare&&rewrites!=null?t.sample().strip().replaceFirst(";\\s*$","").strip():null;
            final CheckedRowQuery checked;
            try{checked=explicitSql==null?null:CheckedRowQuery.parse(explicitSql);}
            catch(IllegalArgumentException outside){
                rewrites.preview(base,t.sample(),include,null);
                base.set("verification",stage("NOT_ATTEMPTED","SOURCE_OUTSIDE_COMPARE_SHAPE","未执行：仅比较无排序、无截断的单表有界列投影。"));continue;
            }
            CheckedRowQuery autoSource=null;
            if(automatic && compare && family==AutomaticShape.Kind.rows){
                try{autoSource=CheckedRowQuery.parseAutomatic(t.sample());}
                catch(IllegalArgumentException outside){
                    skip(base,"SOURCE_OUTSIDE_COMPARE_SHAPE","未执行：自动实测要求有界单表列投影及受支持的过滤条件。");
                    continue;
                }
            }
            final CheckedRowQuery source=autoSource;
            final int itemIndex=i;
            var capture=summary==null?null:new WorkloadIndexSummary.Capture();
            var checkpoint=new AtomicReference<>(base);
            try{
                ObjectNode measured=WorkloadDeadline.run(end,factory,c->{
                    target(c,profile);
                    if(automatic)return AutomaticComparison.run(c,source,t.sample().stripTrailing().replaceFirst(";$",""),
                            admission.prepared(),compare,include,checkpoint,family);
                    if(admission.rewriteMetadataOnly() && admission.indexes()==null){
                        var item=base.deepCopy();
                        rewrites.preview(item,t.sample(),include,c,admission.metadataRewrite());
                        if(indexAdvice)item.putObject("catalogIndexAdvice").put("reasonCode","UNSUPPORTED_INDEX_READ_SHAPE")
                                .put("explanation","该样本已通过改写校验，但不在独立索引分析支持的语法内。");
                        item.set("verification",stage("NOT_ATTEMPTED","REWRITE_METADATA_ONLY","仅为显式规则检查元数据；不对样本做 EXPLAIN，不执行样本或候选。"));
                        return item;
                    }
                    if(checked!=null)return ExplicitRewriteComparison.run(c,itemIndex,explicitSql,checked,admission.prepared(),rewrites,include,profiling,checkpoint);
                    if(admission.metadata()!=null||admission.indexes()!=null){
                        var item=base.deepCopy();
                        try{
                            var hits=(ArrayNode)item.get("findings");
                            if(admission.metadata()!=null)for(var f:admission.metadata().inspect(c))
                                appendMetadataFinding(hits,f,settings.limits());
                            item.set("diagnosis",stage("COMPLETED","METADATA_ONLY","已按当前持久表定义审核；未执行样本。"));
                        }catch(IllegalArgumentException missing){
                            item.set("diagnosis",stage("PARTIAL","METADATA_NOT_CONFIRMED","未能从当前会话的持久表定义证明前提；保留离线诊断。"));
                        }
                        if(admission.queryIndexOnly())skip(item,"INDEX_METADATA_ONLY","仅按当前表定义审核比较和索引；不对样本做 EXPLAIN，不执行样本或建议。");
                        else skip(item,"METADATA_ONLY","该审核只检查目标表定义，不生成或执行写语句。");
                        if(admission.indexes()!=null){
                            var report=admission.indexes().inspectForWorkload(c,capture==null?null:capture.facts);
                            if(admission.queryIndexOnly())for(var f:report.findings()){
                                var hit=item.withArray("findings").addObject().put("code",f.code()).put("advice",f.recommendation())
                                        .put("basis","CURRENT_PERSISTENT_TABLE");
                                var locations=hit.putArray("locations");
                                for(var e:f.evidence()){
                                    var loc=locations.addObject().put("source","example.query").put("metric",e.metric());
                                    loc.set("span",JSON.valueToTree(e.span()));comparisonDomain(loc,e);
                                }
                            }
                            WorkloadIndexAdvice.catalog(item,c,profile.url().substring(profile.url().lastIndexOf('/')+1),report,settings.ddl().indexPrefix(),capture);
                            if(!report.indexSuffixOmissions().isEmpty())item.set("indexSuffixOmissions",JSON.valueToTree(report.indexSuffixOmissions()));
                            if(!report.warnings().isEmpty()){
                                ((ObjectNode)item.get("catalogIndexAdvice")).put("metadataWarningCount",report.warnings().size())
                                        .put("reasonCode","PARTIAL_METADATA");
                                if(admission.queryIndexOnly())item.set("diagnosis",stage("PARTIAL","PARTIAL_METADATA","部分索引元数据未确认；不把缺失的元数据当作没有索引。"));
                            }
                        }
                        if(sampling!=null&&admission.indexes()!=null){
                            if(admission.indexes().catalogOnly())item.putObject("indexSample").put("reasonCode","CATALOG_ONLY_ADMISSION");
                            else sampling.capture(item,c,t.sample(),!admission.queryIndexOnly(),profile.url().substring(profile.url().lastIndexOf('/')+1),settings);
                        }
                        if(rewrites!=null){
                            // An index-only admission does not grant a failed source/target
                            // preflight a second chance through the generic SDK connection.
                            boolean indexOnly=admission.indexes()!=null && !admission.rewriteMetadataOnly();
                            var rewriteConnection=indexOnly && (admission.queryIndexOnly() || rewrites.writeProjectionOnly())?null:c;
                            rewrites.preview(item,t.sample(),include,rewriteConnection,admission.metadataRewrite());
                        }
                        if(admission.rewriteMetadataOnly())item.set("verification",stage("NOT_ATTEMPTED","INDEX_AND_REWRITE_METADATA_ONLY",
                                "已分别复核索引和改写所需的元数据，不执行样本、候选或索引 DDL。"));
                        return item;
                    }
                    String sql=t.sample().strip().replaceFirst(";\\s*$","").strip();boolean supported=true;
                    try{GroupedYearComparison.table(sql);}catch(IllegalArgumentException outside){supported=false;}
                    if(compare && supported){
                        var r=GroupedYearComparison.compare(c,sql,admission.prepared(),a->checkpoint.set(diagnosis(base,a,include)),
                                profiling?p->{var copy=checkpoint.get().deepCopy();copy.set("profiling",p);checkpoint.set(copy);}:null);
                        return measure(checkpoint.get().deepCopy(),r,include);
                    }
                    MysqlAdvisor.PlannedAnalysis inspected;
                    try{inspected=admission.prepared().inspect(c,capture==null?null:capture.facts);}
                    catch(SQLException failure){
                        if(compare || !(failure instanceof ExplainRejectedException) || failure.getErrorCode()!=1267 ||
                                Thread.currentThread().isInterrupted())throw failure;
                        return collationFailure(base,admission.prepared().comparisonDefinitions(c));
                    }
                    var item=diagnosis(base,inspected,include,traditional?settings.explain():null);checkpoint.set(item.deepCopy());
                    if(traditional){
                        try{
                            var plan=admission.prepared().traditional(c,settings.explain(),settings.capture());
                            WorkloadPlan.attach(item,fixedPolicy?plan.withFixedGlossary(settings.explain()):plan,include);
                        }
                        catch(SQLException unavailable){
                            TraditionalPlan.Capture.rethrowSessionFailure(unavailable);
                            item.putObject("traditionalPlan").put("reasonCode","TRADITIONAL_EXPLAIN_UNAVAILABLE").put("upstreamCode","ERR.002");
                        }
                    }
                    if(trace)WorkloadTrace.capture(c,admission.prepared(),item,include);
                    if(sampling!=null)sampling.capture(item,c,t.sample(),false,profile.url().substring(profile.url().lastIndexOf('/')+1),settings);
                    if(indexAdvice&&!compare){
                        WorkloadIndexAdvice.catalog(item,c,profile.url().substring(profile.url().lastIndexOf('/')+1),inspected.report(),settings.ddl().indexPrefix(),capture);
                        if(inspected.metadataWarningCount()>0)((ObjectNode)item.get("catalogIndexAdvice"))
                                .put("metadataWarningCount",inspected.metadataWarningCount()).put("reasonCode","PARTIAL_METADATA");
                    }
                    if(rewrites!=null)rewrites.preview(item,t.sample(),include,c);
                    item.set("verification",stage("NOT_ATTEMPTED",compare?"OUTSIDE_COMPARE_WHITELIST":"ANALYZE_ONLY",
                        compare?"结果形态不在执行白名单内；保留计划和已有候选。":"分析模式不运行代表 SQL 或候选。"));
                    return item;
                },null,automatic && family.expanded());
                items.set(i,measured);
                if(summary!=null)summary.accept(t.checksum(),capture.facts,capture);
                if("RESULT_MISMATCH".equals(measured.at("/verification/reasonCode").asText()) ||
                        "EXPLAIN_COLLATION_CONFLICT".equals(measured.at("/diagnosis/reasonCode").asText()))exit=1;
            }catch(GroupedYearComparison.BudgetExceeded budget){
                var item=checkpoint.get().deepCopy();item.set("verification",stage("NOT_ATTEMPTED","RESULT_BUDGET_EXCEEDED","结果超过行数或字节预算；不比较截断结果，不推断等价或收益。"));items.set(i,item);
            }catch(TargetRejected e){
                var item=base.deepCopy();skip(item,e.code,e.getMessage());items.set(i,item);exit=1;
            }catch(GroupedYearComparison.Rejected e){
                var item=checkpoint.get().deepCopy();item.set("verification",stage("NOT_ATTEMPTED",e.code,e.getMessage()));
                if(e.detailCode!=null)item.withObjectProperty("verification").put("detailCode",e.detailCode);
                items.set(i,item);
            }catch(ExplainRejectedException e){
                var item=checkpoint.get().deepCopy();
                String code=e.permissionDenied()?"EXPLAIN_PERMISSION_DENIED":"EXPLAIN_SERVER_REJECTED";
                String msg=e.permissionDenied()?"服务器拒绝读取普通执行计划所需的权限。":"服务器拒绝了普通 EXPLAIN；未取得该计划。";
                skip(item,code,msg);
                item.set("diagnosis",stage("FAILED",code,msg).put("upstreamCode","ERR.002").put("mysqlErrno",e.getErrorCode()));
                items.set(i,item);exit=1;
            }catch(Exception e){
                var item=checkpoint.get().deepCopy();
                String code=e instanceof SQLTimeoutException || automatic && e instanceof SQLException se && se.getErrorCode()==3024?"TIMEOUT":automatic && e instanceof SQLWarning?"RESULT_WARNING":"ONLINE_FAILURE";
                if(!item.has("originalPlan"))skip(item,code,"在线步骤未完成；检查隔离目标、权限和时限。");
                item.set("verification",stage("FAILED",code,"未完成真库验证；不推断结果一致或性能收益。"));
                items.set(i,item);exit=1;
                if(Thread.currentThread().isInterrupted())end=System.nanoTime();
            }
        }
        if(summary!=null)for(var item:items){
            String code=item.at("/catalogIndexAdvice/reasonCode").asText();
            if(code.isEmpty())code=item.at("/verification/reasonCode").asText();
            if(WorkloadCommand.excluded(item))code=item.at("/diagnosis/reasonCode").asText();
            if(!Set.of("","ANALYZE_ONLY","CATALOG_CHECKED","NO_CATALOG_CANDIDATE").contains(code))
                summary.gap(item.path("checksum").asText(),code);
        }
        return exit;
    }
    static int replay(ObjectNode result,WorkloadRanking.Ranking ranking,WorkloadTarget target,VerificationConnectionFactory factory,
                      boolean include,WorkloadSettings settings,AutomaticShape.Kind family,ReplayInput input){
        var items=result.putArray("items");
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(120);
        int remaining=WorkloadDeadline.Budget.BATCH,requests=0,exit=0;
        for(var row:ranking.rows()){
            var group=items.addObject().put("checksum",row.template().checksum()).put("rank",row.rank())
                    .put("totalSeconds",row.template().seconds()).putObject("replay");
            var samples=group.putArray("samples");
            var budget=new WorkloadDeadline.Budget(end,System.nanoTime(),remaining);
            var pair=input.admit(row,target,settings,family);
            String reason=pair.rejection();
            if(reason==null && end-System.nanoTime()<=0){reason="BATCH_BUDGET_EXHAUSTED";exit=1;}
            if(reason==null){
                var checkpoints=List.of(checkpoint("S1"),checkpoint("S2"));
                var active=new java.util.concurrent.atomic.AtomicInteger();
                try{
                    reason=budget.blocked(System.nanoTime());
                    if(reason==null)reason=WorkloadDeadline.run(budget.deadline,factory,c->{
                        target(c,target);
                        return comparePair(c,pair.samples(),checkpoints,active,include,budget);
                    },budget);
                    if(Set.of("RESULT_MISMATCH","RESULT_WARNING","RESULT_BUDGET_EXCEEDED","INSUFFICIENT_TIME").contains(reason))exit=1;
                }catch(Exception e){
                    reason=e instanceof TargetRejected t?t.code:
                            e instanceof SQLTimeoutException || e instanceof SQLException se && se.getErrorCode()==3024?"TIMEOUT":
                            e instanceof ExplainRejectedException ex?ex.permissionDenied()?"EXPLAIN_PERMISSION_DENIED":"EXPLAIN_SERVER_REJECTED":
                            e instanceof SQLWarning?"RESULT_WARNING":
                            e instanceof GroupedYearComparison.BudgetExceeded?"RESULT_BUDGET_EXCEEDED":"ONLINE_FAILURE";
                    exit=1;
                    if(Thread.currentThread().isInterrupted())end=System.nanoTime();
                }
                for(int i=0;i<2;i++){
                    var sample=checkpoints.get(i).get().deepCopy();
                    if(!sample.at("/optimization/decision").isObject()){
                        String code=i==active.get()?reason:"PEER_NOT_READY";
                        decline(sample,code,null);
                    }
                    if(include)sample.withObjectProperty("_private").put("sourceSql",pair.samples().get(i).sql());
                    samples.add(sample);
                }
            }
            group.put("status","INCONCLUSIVE").put("reasonCode",reason);
            budget.report(group);
            remaining-=budget.executions();requests+=budget.requests();
        }
        result.putObject("replayBudget").put("businessExecutions",WorkloadDeadline.Budget.BATCH-remaining)
                .put("remainingExecutions",remaining).put("jdbcRequests",requests);
        return exit;
    }
    private static AtomicReference<ObjectNode> checkpoint(String id){
        var sample=JSON.createObjectNode().put("id",id);
        sample.putArray("findings");
        return new AtomicReference<>(sample);
    }
    private static void decline(ObjectNode sample,String code,String detail){
        AutomaticReport.decline(sample,code,"未完成双样本验证。");
        var stage=stage("NOT_COMPLETED",code,"未完成双样本验证。");
        if(detail!=null)stage.put("detailCode",detail);
        sample.set("verification",stage);
    }
    private static String comparePair(Connection c,List<ReplayInput.Sample> pair,List<AtomicReference<ObjectNode>> checkpoints,
            java.util.concurrent.atomic.AtomicInteger active,boolean include,WorkloadDeadline.Budget budget)throws Exception{
        try(var s=c.createStatement()){
            s.setQueryTimeout(5);
            s.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            try{
                var plans=new ArrayList<AutomaticComparison.Plan>();
                String skip=null;
                for(int i=0;i<2;i++){
                    active.set(i);
                    var source=pair.get(i);var checkpoint=checkpoints.get(i);
                    try{
                        var plan=AutomaticComparison.planInSnapshot(c,s,null,source.sql(),source.prepared(),include,checkpoint);
                        if(plan==null)skip=checkpoint.get().at("/verification/reasonCode").asText();
                        else if(plan.queries().size()!=2)skip="REPLAY_SHAPE_MISMATCH";
                        else plans.add(plan);
                    }catch(GroupedYearComparison.Rejected e){
                        var copy=checkpoint.get().deepCopy();decline(copy,e.code,e.detailCode);checkpoint.set(copy);
                        skip=e.code;
                    }
                }
                if(skip!=null)return skip;
                if(!sameEdits(plans.getFirst().item(),plans.getLast().item()))return "REPLAY_SHAPE_MISMATCH";
                for(int i=0;i<2;i++){
                    active.set(i);
                    var plan=plans.get(i);var checkpoint=checkpoints.get(i);
                    String blocked=budget.blocked(System.nanoTime());
                    if(blocked!=null)return blocked;
                    budget.start(plan.queries());
                    var measured=AutomaticComparison.compareInSnapshot(s,plan,checkpoint,true);
                    checkpoint.set(measured);
                    String status=measured.at("/optimization/candidates/0/status").asText();
                    if(!"COMPARED".equals(status))return status;
                }
                return "COMPLETED";
            }finally{s.execute("ROLLBACK");}
        }
    }
    static boolean sameEdits(JsonNode a,JsonNode b){
        String path="/optimization/candidates/0/edits";
        var left=a.at(path);var right=b.at(path);
        if(left.isEmpty() || left.size()!=right.size())return false;
        for(int i=0;i<left.size();i++)for(String key:List.of("rule","blockId"))
            if(!left.get(i).path(key).equals(right.get(i).path(key)))return false;
        return true;
    }
    // Shared public rendering for findings that depend on confirmed table definitions.
    static void appendMetadataFinding(ArrayNode hits,Finding f,ReviewLimits limits){
        var h=hits.addObject().put("code",f.code()).put("advice",f.recommendation());
        if(f.evidence().stream().anyMatch(e->e.metric().equals("duplicate_index_name")))
            h.put("reasonCode","EXISTING_INDEX_NAME").put("basis","CURRENT_PERSISTENT_TABLE")
                .put("upstreamLevel","L2").put("correspondingMysqlErrno",1061).put("executedDdl",false);
        if("CLA.016".equals(f.code())){
            boolean read=f.evidence().stream().anyMatch(e->"primary_key_read_in_set".equals(e.metric()));
            h.put("reasonCode",read?"PRIMARY_KEY_READ_IN_SET":"PRIMARY_KEY_ASSIGNMENT")
                .put("basis","CURRENT_PERSISTENT_TABLE").put("executed",false);
        }
        var locations=h.putArray("locations");
        for(var e:f.evidence()){
            var loc=locations.addObject().put("source","example.query").put("metric",e.metric());
            loc.set("span",JSON.valueToTree(e.span()));
            comparisonDomain(loc,e);
            if("projectedLobColumns".equals(e.metric()) && e.value() instanceof Integer count){
                loc.put("value",count).put("unit","columns");
                int threshold=limits.get(ReviewLimits.Limit.LOB_COLUMNS);
                h.put("basis","PROJECTED_PERSISTENT_TABLE").put("executedDdl",false).put("threshold",threshold)
                        .put("message","按当前表定义推算，变更后有 "+count+" 个 TEXT/BLOB 列，超过阈值 "+threshold+"。");
            }
        }
    }
    private static final Set<String> COMPARISON_DOMAINS=Set.of("columnType","literalFamily","leftType","rightType",
            "leftCharset","rightCharset","leftCollation","rightCollation");
    private static void comparisonDomain(ObjectNode loc,Evidence e){
        if(e.metric().equals("blockId") && e.value() instanceof Integer block)loc.put("value",block).put("unit","block");
        if(COMPARISON_DOMAINS.contains(e.metric()) && e.value() instanceof String domain && domain.matches("[A-Za-z0-9_]{1,64}"))
            loc.put("value",domain);
    }
    private static ObjectNode collationFailure(ObjectNode base,AnalysisReport definitions){
        var item=base.deepCopy();var hits=item.withArray("findings");
        for(var f:definitions.findings()){
            if(!"ARG.003".equals(f.code()) || f.evidence().stream().noneMatch(e->
                    "leftCollation".equals(e.metric()) || "leftCharset".equals(e.metric())))continue;
            var h=hits.addObject().put("code",f.code()).put("basis","PERSISTENT_COLUMN_DEFINITIONS").put("advice",f.recommendation());
            var loc=h.putArray("locations");
            for(var e:f.evidence()){
                var l=loc.addObject().put("source","example.query").put("metric",e.metric());
                l.set("span",JSON.valueToTree(e.span()));
                comparisonDomain(l,e);
            }
        }
        var stage=stage("PARTIAL","EXPLAIN_COLLATION_CONFLICT","MySQL 因排序规则冲突未生成计划；仅报告可绑定的列定义差异，不推断扫描或根因位置。");
        stage.put("upstreamCode","ERR.002").put("mysqlErrno",1267).put("metadataWarningCount",definitions.warnings().size());item.set("diagnosis",stage);
        skip(item,"EXPLAIN_COLLATION_CONFLICT","缺少执行计划；未运行样本或候选。");
        return item;
    }
    private static void skip(ObjectNode item,String code,String msg){
        item.set("rewrite",stage("NOT_ATTEMPTED",code,msg));
        item.set("verification",stage("NOT_ATTEMPTED",code,msg));
    }
}
