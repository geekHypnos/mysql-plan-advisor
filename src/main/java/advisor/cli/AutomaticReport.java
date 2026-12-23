package advisor.cli;

import advisor.core.*;
import advisor.workload.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintWriter;
import java.util.*;
import static advisor.cli.WorkloadOnline.*;

final class AutomaticReport {
    private AutomaticReport(){}
    static ObjectNode planned(ObjectNode base,MysqlAdvisor.AutomaticAnalysis analysis,boolean include){
        var item=diagnosis(base,analysis.baseline(),include);
        var opt=item.putObject("optimization");
        opt.putObject("baseline").set("accessPlan",item.get("originalPlan"));
        var options=analysis.alternatives();
        opt.set("skips",JSON.valueToTree(options.skips()));
        var rows=opt.putArray("candidates");
        var legacy=item.putArray("candidates");
        var privateSql=include?item.withObjectProperty("_private").putArray("candidateSql"):null;
        for(var c:options.choices()){
            var node=rows.addObject().put("id",c.id()).put("admitted",false).put("status","PENDING_VALIDATION");
            node.set("edits",JSON.valueToTree(c.edits()));node.set("preconditions",JSON.valueToTree(c.preconditions()));
            legacy.addObject().put("id",c.id()).put("executableDisplay",false);
            if(include){
                item.withObjectProperty("_private").withObjectProperty("candidatePaths").put(c.id(),"/candidateSql/"+privateSql.size());
                privateSql.add(c.sql());
            }
        }
        if(rows.isEmpty()){
            var why=options.skips().getFirst();
            item.set("rewrite",stage("NO_CANDIDATE",why.reasonCode(),why.reason()));
            item.set("verification",stage("NOT_ATTEMPTED",why.reasonCode(),why.reason()));
            decline(item,why.reasonCode(),why.reason());
        }else{
            item.set("rewrite",stage("COMPLETED","CANDIDATE_GENERATED","已生成候选；结果及收益以验证阶段为准。"));
            item.set("verification",stage("NOT_ATTEMPTED","ANALYZE_ONLY","仅生成方案，不执行样本或候选。"));
        }
        return item;
    }
    static void decline(ObjectNode item,String code,String detail){
        var opt=item.withObjectProperty("optimization");
        opt.withArray("candidates");
        if(!opt.has("baseline"))opt.putObject("baseline");
        for(var candidate:opt.path("candidates")){
            if("PENDING_VALIDATION".equals(candidate.path("status").asText()))
                ((ObjectNode)candidate).put("status","NOT_MEASURED").put("reasonCode",code);
        }
        boolean partial=!opt.path("candidates").isEmpty() || Set.of("TIMEOUT","BATCH_BUDGET_EXHAUSTED","ONLINE_FAILURE","RESULT_WARNING","RESULT_BUDGET_EXCEEDED").contains(code);
        opt.set("decision",stage(partial?"INCONCLUSIVE":"NO_ELIGIBLE_CANDIDATE",code,detail));
    }
    private static List<OptimizationDecision.Sample> metrics(ObjectNode node,List<GroupedYearComparison.Run> observations){
        node.set("rounds",JSON.valueToTree(observations));
        if(observations.size()==8){
            if(observations.stream().allMatch(v->v.serverMs()!=null))
                node.put("serverMsMedian",GroupedYearComparison.median(observations.stream().mapToDouble(v->v.serverMs()).toArray()));
            if(observations.stream().allMatch(v->v.rowsExamined()!=null))
                node.put("rowsExaminedMedian",GroupedYearComparison.median(observations.stream().mapToDouble(v->v.rowsExamined()).toArray()));
        }
        return observations.stream().map(r->new OptimizationDecision.Sample(r.rowsExamined(),r.serverMs(),r.reasonCode())).toList();
    }
    static void partial(ObjectNode item,AutomaticTrials trials){
        observations(item,trials,false);
    }
    static void measured(ObjectNode item,AutomaticTrials trials){
        observations(item,trials,true);
    }
    static void measured(ObjectNode item,AutomaticTrials trials,boolean suppressEmpty){
        measured(item,trials);
        if(!suppressEmpty || trials.rowCount()!=0 || !trials.failures().isEmpty())return;
        var decision=(ObjectNode)item.at("/optimization/decision");
        if("INCONCLUSIVE".equals(decision.path("status").asText()))return;
        decision.put("status","NO_GAIN").put("reasonCode","EMPTY_RESULT").putNull("winner")
                .put("explanation","结果均为空，保留实测但不推荐。").putArray("leaders");
        item.set("verification",stage("COMPLETED","EMPTY_RESULT","结果均为空，不推断收益。"));
    }
    private static void observations(ObjectNode item,AutomaticTrials trials,boolean finished){
        var opt=(ObjectNode)item.path("optimization");
        opt.put("counterSource",GroupedYearComparison.SOURCE).put("counterScope","STATEMENT")
                .put("warmupRounds",1).put("resultRows",trials.rowCount());
        if(!opt.has("comparison"))opt.put("comparison","TYPED_UNORDERED_MULTISET");
        opt.put("orderConvention","0=baseline,1..3=candidates; first row=warmup");
        opt.set("metrics",JSON.valueToTree(GroupedYearComparison.METRICS));
        opt.set("order",JSON.valueToTree(trials.order()));
        var original=(ObjectNode)opt.get("baseline");
        var before=metrics(original,trials.runs().getFirst());
        var alternatives=new ArrayList<OptimizationDecision.Candidate>();
        for(int i=1;i<trials.runs().size();i++){
            var node=(ObjectNode)opt.path("candidates").get(i-1);
            var readings=metrics(node,trials.runs().get(i));
            String fail=trials.failures().get(i);
            if(!finished && fail==null)continue;
            if(fail==null)node.put("equalResults",true);
            else if(fail.equals("RESULT_MISMATCH"))node.put("equalResults",false);
            node.put("status",fail==null?"COMPARED":fail);
            alternatives.add(new OptimizationDecision.Candidate(node.path("id").asText(),readings,fail));
        }
        if(!finished)return;
        var d=OptimizationDecision.decide(before,alternatives);
        opt.set("decision",JSON.valueToTree(d));
        String code=trials.failures().containsValue("RESULT_MISMATCH")?"RESULT_MISMATCH":
                d.status().equals("INCONCLUSIVE")?d.reasonCode():"MEASURED";
        item.set("verification",stage("COMPLETED",code,d.explanation()));
    }
    static void finish(ObjectNode result,PtDigestReader.Digest digest,boolean business){
        var located=new HashSet<String>();
        var outcomes=new ArrayList<OptimizationCoverage.Outcome>();
        var samples=new HashMap<String,String>();
        for(var t:digest.classes())samples.put(t.checksum(),t.sample());
        for(var raw:result.path("items")){
            var item=(ObjectNode)raw;
            String sql=samples.get(item.path("checksum").asText());
            if(item.has("_private") && sql!=null)item.withObjectProperty("_private").put("sourceSql",sql);
            if(!item.at("/optimization/decision").isObject()){
                var stage=item.path("verification");
                String code=stage.path("reasonCode").asText();
                if(code.equals("OFFLINE_MODE")){
                    String why=item.at("/diagnosis/reasonCode").asText();
                    if(why.equals("NO_SAMPLE") || why.equals("POSSIBLY_TRUNCATED") || WorkloadCommand.excluded(item))
                        stage=item.path("diagnosis");
                    else if(sql==null || !sql.stripLeading().matches("(?is)SELECT\\b.*"))
                        stage=stage("NOT_ATTEMPTED","OFFLINE_AUDIT_ONLY","该语句只做静态审核；自动验证仅支持受限 SELECT。");
                    else stage=stage("NOT_ATTEMPTED","METADATA_REQUIRED","离线只诊断；需要独立样本证明及隔离库元数据。");
                }
                decline(item,stage.path("reasonCode").asText(),stage.path("explanation").asText());
            }
            var opt=item.path("optimization");var decision=opt.path("decision");
            boolean admitted=false,equal=false,measured=false;
            for(var c:opt.path("candidates")){
                admitted|=c.path("admitted").asBoolean();
                equal|=c.path("equalResults").asBoolean();
                measured|=c.path("equalResults").asBoolean() && complete(c)&&complete(opt.path("baseline"));
            }
            String checksum=item.path("checksum").asText();
            boolean diagnosed=business?"COMPLETED".equals(item.at("/diagnosis/status").asText()):!item.path("findings").isEmpty();
            if(business && diagnosed)for(var hit:item.path("findings"))
                if(!hit.path("locations").isEmpty())located.add(checksum);
            outcomes.add(new OptimizationCoverage.Outcome(checksum,diagnosed,
                    !opt.path("candidates").isEmpty(),admitted,equal,measured,
                    "RECOMMENDED".equals(decision.path("status").asText()),decision.path("reasonCode").asText()));
        }
        result.set("optimizationCoverage",JSON.valueToTree(OptimizationCoverage.summarize(digest,outcomes,business?located:null)));
    }
    private static boolean complete(JsonNode n){return n.hasNonNull("serverMsMedian")&&n.hasNonNull("rowsExaminedMedian");}
    // The public report is constructed from scalar fields only; SQL, dictionary identifiers,
    // upstream prose, and unrecognized nested properties are never copied into it.
    private static ObjectNode fields(JsonNode source,String... names){
        var result=JSON.createObjectNode();
        for(String key:names)if(source.path(key).isValueNode())result.set(key,source.get(key));
        return result;
    }
    private static ObjectNode located(JsonNode source,String... names){
        var result=fields(source,names);
        if(source.hasNonNull("span"))result.set("span",fields(source.get("span"),"start","end"));
        return result;
    }
    // Follow only paths emitted by JsonPlanParser. Never infer block identity from array order.
    static void annotate(JsonNode plan,JsonNode document){
        for(var raw:plan){
            var row=(ObjectNode)raw;
            var node=document.path("query_block");
            var block=node.path("select_id");
            boolean materialized=false,temporary=false;
            for(String part:row.path("path").asText().split("/")){
                if(part.equals("root"))continue;
                int i=part.indexOf('[');
                if(i<0)node=node.path(part);
                else node=node.path(part.substring(0,i)).path(Integer.parseInt(part.substring(i+1,part.length()-1)));
                if(part.equals("query_block"))block=node.path("select_id");
                materialized|=part.equals("materialized_from_subquery");
                temporary|=node.path("using_temporary_table").isBoolean() && node.path("using_temporary_table").booleanValue();
            }
            row.put("queryBlock","UNKNOWN");
            if(block.isIntegralNumber() && block.canConvertToInt() && block.intValue()>0)row.put("queryBlock",block.intValue());
            String key=node.path("key").textValue();
            row.put("indexRole",key!=null && !key.isBlank()?"SELECTED":
                    !node.has("key") && "ALL".equals(node.path("access_type").textValue())?"NONE":"UNKNOWN");
            if(materialized || node.path("materialized_from_subquery").path("query_block").isObject())row.put("materialized",true);
            if(temporary)row.put("temporary",true);
            if(node.path("first_match").isTextual() && !node.path("first_match").textValue().isBlank())row.put("firstMatch",true);
        }
    }
    private static void accesses(JsonNode source,ObjectNode result,String key){
        if(!source.has(key))return;
        var plan=result.putArray(key);
        for(var access:source.path(key)){
            var entry=plan.addObject();
            String path=access.path("path").asText();
            if(path.matches("root[/a-z_0-9\\[\\]]+"))entry.put("path",path);
            if(access.has("indexRole")){
                var role=access.path("indexRole").textValue();
                entry.put("indexRole","SELECTED".equals(role)||"NONE".equals(role)?role:"UNKNOWN");
                var block=access.path("queryBlock");
                if(block.isIntegralNumber() && block.canConvertToInt() && block.intValue()>0)entry.put("queryBlock",block.intValue());
                else entry.put("queryBlock","UNKNOWN");
                var estimate=access.path("estimatedRowsPerScan");
                if(estimate.isIntegralNumber() && estimate.canConvertToLong() && estimate.longValue()>=0)entry.put("estimatedRowsPerScan",estimate.longValue());
                for(String flag:List.of("materialized","temporary","firstMatch"))
                    if(access.path(flag).isBoolean() && access.path(flag).booleanValue())entry.put(flag,true);
            }
            String type=access.path("access").asText();
            if(Set.of("system","const","eq_ref","ref","fulltext","ref_or_null","index_merge","unique_subquery",
                    "index_subquery","range","index","ALL").contains(type))entry.put("access",type);
        }
    }
    enum PlanNote {
        FIRST_MATCH("原计划已使用 FirstMatch 半连接。"),
        MATERIALIZATION("仅候选观察到物化，可能增加物化成本。"),
        SAME_ACCESS("可比节点的访问方式与选键一致，未观察到访问路径改善。"),
        UNPAIRED("计划不能可靠配对，仅并列展示，不分摊整句检查行数。");
        final String message;
        PlanNote(String message){this.message=message;}
    }
    private static boolean observed(JsonNode plan,String flag){
        for(var access:plan)if(access.path(flag).booleanValue())return true;
        return false;
    }
    static void explainAccess(JsonNode before,ObjectNode candidate,PlanComparison.Mode mode){
        var after=candidate.path("accessPlan");
        var notes=candidate.putArray("planNotes");
        if(observed(before,"firstMatch"))notes.add(PlanNote.FIRST_MATCH.name());
        if(!before.isEmpty() && !observed(before,"materialized") && observed(after,"materialized"))
            notes.add(PlanNote.MATERIALIZATION.name());
        if(mode==PlanComparison.Mode.SIDE_BY_SIDE)notes.add(PlanNote.UNPAIRED.name());
        else if(before.size()==1 && after.size()==1){
            var a=before.get(0);var b=after.get(0);
            // Compare actual keys before removing their names, never just SELECTED vs SELECTED.
            if(a.path("queryBlock").isIntegralNumber() && a.path("queryBlock").equals(b.path("queryBlock"))
                    && a.path("access").isTextual() && a.path("access").equals(b.path("access"))
                    && !"UNKNOWN".equals(a.path("indexRole").asText("UNKNOWN"))
                    && a.path("indexRole").equals(b.path("indexRole")) && a.path("index").equals(b.path("index")))
                notes.add(PlanNote.SAME_ACCESS.name());
        }
        String rule=candidate.at("/edits/0/rule").asText();
        switch(rule){
            case "OR_EQ_TO_IN" -> candidate.put("soarRule","or2in");
            case "POSITIVE_IN_SEMIJOIN" -> candidate.put("soarRule","sub2join");
            case "GROUP_KEY_IN_PUSH" -> candidate.put("soarRule","having");
        }
    }
    private static ObjectNode side(JsonNode source){
        var result=fields(source,"id","admitted","status","reasonCode","equalResults","rowsExaminedMedian","serverMsMedian","pairing");
        accesses(source,result,"accessPlan");
        String soar=source.path("soarRule").asText();
        if(Set.of("having","or2in","sub2join").contains(soar))result.put("soarRule",soar);
        if(source.has("planNotes")){
            var notes=result.putArray("planNotes");
            for(var note:source.path("planNotes"))for(var allowed:PlanNote.values())
                if(allowed.name().equals(note.textValue()))notes.add(allowed.name());
        }
        if(source.has("rounds")){
            var rounds=result.putArray("rounds");
            for(var r:source.path("rounds"))rounds.add(fields(r,"rowsExamined","serverMs","reasonCode"));
        }
        if(source.has("edits")){
            var edits=result.putArray("edits");
            for(var e:source.path("edits"))edits.add(located(e,"rule","blockId"));
        }
        return result;
    }
    private static ObjectNode publicStage(JsonNode source){
        var result=fields(source,"status","reasonCode","detailCode");
        var detail=result.path("detailCode").asText(result.path("reasonCode").asText());
        for(var issue:AutomaticShape.Issue.values())if(issue.name().equals(detail))
            return result.put("explanation",issue.advice());
        return result.put("explanation",switch(source.path("reasonCode").asText()){
            case "UNATTRIBUTED_COUNTERS"->"无法将计数归属到本次执行，请检查 Performance Schema 历史记录。";
            case "ALREADY_COVERED"->"原计划已用覆盖索引按序取页，不再额外回表。";
            case "COUNTERS_PERMISSION_DENIED"->"无法读取语句计数，保留结果对照但不推荐。";
            case "RESULT_WARNING"->"查询产生警告，已停止本次比较。";
            case "RESULT_BUDGET_EXCEEDED"->"结果超过行数或字节上限，不比较截断数据。";
            case "MEASURED"->"当前快照下结果一致，计数完整。";
            case "EMPTY_RESULT"->"两侧结果均为空，不推断收益。";
            case "RESULT_MISMATCH"->"候选改变结果，不可采用。";
            case "TIMEOUT"->"验证超过时限，已停止。";
            case "RECOMMENDED"->"仅当前样本达到推荐门槛。";
            case "NO_GAIN"->"当前样本未达到推荐门槛。";
            case "CANDIDATE_GENERATED"->"已生成候选，收益以实测为准。";
            case "ESTIMATED_PLAN"->"普通执行计划，非实测。";
            default->"请核对阶段、原因码和证据。";
        });
    }
    static ObjectNode publicSample(JsonNode source){
        var sample=fields(source,"id","rank","checksum","calls","totalSeconds","meanMs","sharePct");
        for(String stage:List.of("diagnosis","rewrite","verification"))if(source.has(stage))
            sample.set(stage,publicStage(source.get(stage)));
        accesses(source,sample,"originalPlan");
        var hits=sample.putArray("findings");
        for(var hit:source.path("findings")){
            var row=fields(hit,"code","reasonCode");hits.add(row);
            var locations=row.putArray("locations");
            for(var point:hit.path("locations"))locations.add(located(point,"source","metric","path"));
        }
        var raw=source.path("optimization");
        var opt=fields(raw,"comparison","dateIntegrity","counterSource","counterScope","warmupRounds","resultRows","orderConvention");
        sample.set("optimization",opt);
        opt.set("baseline",side(raw.path("baseline")));
        var candidates=opt.putArray("candidates");
        for(var c:raw.path("candidates"))candidates.add(side(c));
        var skips=opt.putArray("skips");
        for(var skip:raw.path("skips"))skips.add(located(skip,"rule","reasonCode")
                .put("reason",publicStage(skip).path("explanation").asText()));
        if(raw.has("order")){
            var order=opt.putArray("order");
            for(var round:raw.get("order")){
                var slots=order.addArray();
                for(var slot:round)if(slot.isInt())slots.add(slot.intValue());
            }
            opt.set("metrics",JSON.valueToTree(GroupedYearComparison.METRICS));
        }
        var d=raw.path("decision");
        var decision=publicStage(d);
        if(d.has("winner") && d.get("winner").isValueNode())decision.set("winner",d.get("winner"));
        opt.set("decision",decision);
        if(d.has("thresholds"))decision.set("thresholds",JSON.valueToTree(OptimizationDecision.POLICY));
        var leaders=decision.putArray("leaders");
        for(var leader:d.path("leaders"))if(leader.asText().matches("C[1-3]"))leaders.add(leader.asText());
        var scores=decision.putArray("scores");
        for(var score:d.path("scores"))scores.add(fields(score,"id","reasonCode","wins","serverMsDelta","rowsDelta"));
        return sample;
    }
    static ObjectNode publicBatch(ObjectNode raw){
        var result=fields(raw,"schemaVersion","mode","importedCount","selectedCount","denominatorSeconds","denominatorScope");
        var items=result.putArray("items");
        for(var item:raw.path("items")){
            if(!item.has("replay")){items.add(publicSample(item));continue;}
            var row=fields(item,"checksum","rank","totalSeconds");items.add(row);
            var g=item.get("replay");
            var group=fields(g,"status","reasonCode","businessExecutions","remainingExecutions","jdbcRequests",
                    "counterRequests","explainRequests","dateChecks","metadataAndSessionRequests");
            row.set("replay",group);
            var samples=group.putArray("samples");
            for(var sample:g.path("samples"))samples.add(publicSample(sample));
        }
        if(raw.has("replayBudget"))result.set("replayBudget",fields(raw.get("replayBudget"),"businessExecutions","remainingExecutions",
                "jdbcRequests","completedSamples","selectedSamples","completionPct"));
        if(raw.has("coverage"))result.set("coverage",fields(raw.get("coverage"),"selectedDenominator","withFinding","withCandidate",
                "resultCompared","equalWithCompleteCounters"));
        var summary=raw.path("optimizationCoverage");
        var coverage=fields(summary,"importedTemplates","importedSeconds");
        result.set("optimizationCoverage",coverage);
        var stages=coverage.putObject("stages");
        for(String stage:List.of("diagnosed","located","generated","admitted","equalResults","measured","recommended","allSampledGain"))
            if(summary.path("stages").has(stage))stages.set(stage,fields(summary.path("stages").get(stage),
                    "templates","seconds","templatePct","secondsPct"));
        var reasons=coverage.putObject("reasons");
        summary.path("reasons").properties().forEach(e->{if(e.getValue().isInt())reasons.put(e.getKey(),e.getValue().intValue());});
        var gaps=coverage.putArray("uncovered");
        for(var gap:summary.path("uncovered"))gaps.add(fields(gap,"checksum","seconds","reasonCode"));
        return result;
    }
    private static boolean measuredSample(JsonNode sample){
        var c=sample.at("/optimization/candidates/0");
        return c.path("equalResults").asBoolean() && complete(c) && complete(sample.at("/optimization/baseline"));
    }
    private static boolean regression(JsonNode sample){
        if(!measuredSample(sample))return false;
        var original=sample.at("/optimization/baseline/rounds");
        var candidate=sample.at("/optimization/candidates/0/rounds");
        if(original.size()!=8 || candidate.size()!=8)return false;
        var before=new ArrayList<java.math.BigDecimal>();
        var after=new ArrayList<java.math.BigDecimal>();
        int slower=0;
        for(int i=0;i<8;i++){
            before.add(original.get(i).get("serverMs").decimalValue());
            after.add(candidate.get(i).get("serverMs").decimalValue());
            if(after.get(i).compareTo(before.get(i))>0)slower++;
        }
        before.sort(null);after.sort(null);
        // Twice the medians: no rounded percentages or binary subtraction at the boundary.
        var base=before.get(3).add(before.get(4));
        var delta=after.get(3).add(after.get(4)).subtract(base);
        return slower>=6 && delta.compareTo(java.math.BigDecimal.TWO)>=0 && delta.movePointRight(1).compareTo(base)>=0;
    }
    static void replayDecision(ObjectNode group){
        var samples=group.path("samples");
        boolean mismatch=false,regression=false,gain=true;
        boolean full=samples.size()==2 && sameEdits(samples.get(0),samples.get(1));
        String reason=group.path("reasonCode").asText();
        for(var sample:samples){
            mismatch|="RESULT_MISMATCH".equals(sample.at("/verification/reasonCode").asText());
            regression|=regression(sample);
            if(!measuredSample(sample)){
                full=false;
                if("COMPLETED".equals(reason))reason=sample.at("/verification/reasonCode").asText("INCOMPLETE_COUNTERS");
            }
            gain&="RECOMMENDED".equals(sample.at("/optimization/decision/status").asText())
                    && sample.at("/optimization/resultRows").asInt()>0;
        }
        boolean completed="COMPLETED".equals(reason);
        String status=mismatch?"RESULT_MISMATCH":regression?"REGRESSION":!full || !completed?"INCONCLUSIVE":
                gain?"ALL_SAMPLED_GAIN":"NO_UNIFORM_GAIN";
        group.put("status",status).put("reasonCode",completed?status:reason);
    }
    private static boolean located(JsonNode sample){
        for(var hit:sample.path("findings"))if(!hit.path("locations").isEmpty())return true;
        for(var edit:sample.at("/optimization/candidates/0/edits"))if(edit.hasNonNull("span"))return true;
        return false;
    }
    static void finishReplay(ObjectNode result,PtDigestReader.Digest digest){
        var outcomes=new ArrayList<OptimizationCoverage.Outcome>();
        var located=new HashSet<String>();
        int completed=0;
        for(var item:result.path("items")){
            var group=(ObjectNode)item.get("replay");
            replayDecision(group);
            var samples=group.path("samples");
            String checksum=item.get("checksum").asText();
            boolean pair=samples.size()==2;
            boolean diagnosed=pair,positions=pair,generated=pair && sameEdits(samples.get(0),samples.get(1));
            boolean admitted=generated,equal=generated,measured=generated;
            for(var sample:samples){
                diagnosed&="COMPLETED".equals(sample.at("/diagnosis/status").asText());
                positions&=located(sample);
                admitted&=sample.at("/optimization/candidates/0/admitted").asBoolean();
                equal&=sample.at("/optimization/candidates/0/equalResults").asBoolean();
                measured&=measuredSample(sample);
                if(measuredSample(sample))completed++;
            }
            if(positions)located.add(checksum);
            outcomes.add(new OptimizationCoverage.Outcome(checksum,diagnosed,generated,admitted,equal,measured,false,
                    group.get("reasonCode").asText()));
        }
        int selected=2*outcomes.size();
        var budget=result.withObjectProperty("replayBudget").put("completedSamples",completed).put("selectedSamples",selected);
        if(selected==0)budget.putNull("completionPct");else budget.put("completionPct",100.0*completed/selected);
        result.set("optimizationCoverage",JSON.valueToTree(OptimizationCoverage.replay(digest,outcomes,located)));
    }
    static void printReplay(JsonNode report,PrintWriter out){
        for(var row:report.path("items")){
            var group=row.path("replay");
            out.printf("%s [%s/%s] 业务执行 %d 次；剩余 %d 次；JDBC %d 次。%n",row.path("checksum").asText(),
                    group.path("status").asText(),group.path("reasonCode").asText(),group.path("businessExecutions").asInt(),
                    group.path("remainingExecutions").asInt(),group.path("jdbcRequests").asInt());
            for(var sample:group.path("samples")){
                out.print(sample.path("id").asText()+" ");
                print(sample,out,false);
            }
        }
        out.println("回放预算："+report.get("replayBudget"));
        out.println("导入模板覆盖："+report.get("optimizationCoverage"));
    }
    static void print(JsonNode item,PrintWriter out,boolean direct){
        var opt=item.path("optimization");var decision=opt.path("decision");
        var detail=item.at("/verification/detailCode");
        if(detail.isTextual())out.printf("准入条件 [%s] %s%n",detail.asText(),item.at("/verification/explanation").asText());
        out.printf("自动优化 [%s/%s] %s %s%n",decision.path("status").asText(),decision.path("reasonCode").asText(),decision.path("winner").asText(""),decision.path("explanation").asText());
        if(opt.has("counterSource"))out.printf("仅当前快照；%s，预热 1 轮，正式至多 8 轮。计数来源 %s。%n",
                opt.path("comparison").asText(),opt.path("counterSource").asText());
        var before=opt.path("baseline");
        if(before.has("accessPlan"))side("原文",before,out);
        int pos=0;
        for(var c:opt.path("candidates")){
            String id=c.path("id").asText();
            if(direct)out.printf("%s SQL：%s%n",id,item.at("/_private/candidateSql/"+pos).asText());
            side(id,c,out);
            if(c.has("soarRule"))out.printf("%s SOAR %s [%s] %s%n",id,c.path("soarRule").asText(),
                    c.at("/edits/0/rule").asText(),c.at("/edits/0/span"));
            for(var note:c.path("planNotes"))for(var allowed:PlanNote.values())
                if(allowed.name().equals(note.textValue()))out.printf("[%s] %s%n",allowed,allowed.message);
            pos++;
        }
        for(var row:decision.path("scores"))out.printf("%s [%s] 配对胜次 %s；耗时变化 %s ms，检查行数变化 %s%n",
                row.path("id").asText(),row.path("reasonCode").asText(),row.path("wins").asText("未知"),
                row.path("serverMsDelta").asText("未知"),row.path("rowsDelta").asText("未知"));
        for(var skip:opt.path("skips"))out.printf("%s [%s] %s%n",skip.path("rule").asText(),skip.path("reasonCode").asText(),skip.path("reason").asText());
    }
    private static void side(String id,JsonNode node,PrintWriter out){
        out.printf("%s 计划 %s；结果一致 %s；实际检查 %s 行，服务器耗时 %s ms（%d 轮）%n",id,node.path("accessPlan"),
                node.path("equalResults").asText("—"),node.path("rowsExaminedMedian").asText("未知"),
                node.path("serverMsMedian").asText("未知"),node.path("rounds").size());
    }
}
