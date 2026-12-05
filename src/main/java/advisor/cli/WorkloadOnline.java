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
    private static String masked(String sql){
        // Only for a candidate already validated by the local generators. Drop all
        // lexical trivia (including comments) and mask quoted or numeric literals.
        var p=net.sf.jsqlparser.parser.CCJSqlParserUtil.newParser(sql);var words=new StringJoiner(" ");
        for(var t=p.getNextToken();t.kind!=0;t=p.getNextToken()){
            String w=t.image;words.add(w.startsWith("'") || w.startsWith("\"") || Character.isDigit(w.charAt(0))?"?":w);
        }
        return words.toString();
    }
    static ArrayNode accesses(String json){
        var a=JSON.createArrayNode();
        new MysqlAdvisor().parseExplain(json).tableAccesses().forEach(n->{
            var row=a.addObject().put("path",n.path());
            n.accessType().ifPresent(v->row.put("access",v));n.chosenKey().ifPresent(v->row.put("index",v));
            n.estimatedRows().ifPresent(v->row.put("estimatedRowsPerScan",v));
        });
        return a;
    }
    static ObjectNode diagnosis(ObjectNode base,MysqlAdvisor.PlannedAnalysis analysis,boolean include){
        var item=base.deepCopy();var a=analysis.report();var hits=(ArrayNode)item.get("findings");
        for(var f:a.findings()){
            var h=hits.addObject().put("code",f.code()).put("advice",f.recommendation());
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
        item.set("originalPlan",accesses(analysis.originalPlanJson()));
        var privateData=include?item.putObject("_private"):null;
        if(include)try{privateData.set("originalPlan",JSON.readTree(analysis.originalPlanJson()));}catch(Exception e){throw new IllegalStateException(e);}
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
                .put("measuredPairs",r.measuredPairs()).put("warmupPairs",1);
        m.set("measuredSpeedup",JSON.valueToTree(r.measuredSpeedup()));
        var delta=m.putObject("changeAfterMinusBefore");
        difference(delta,"rowsExamined",r.original().medianRowsExamined(),r.optimized().medianRowsExamined());
        difference(delta,"serverMs",r.original().medianServerMs(),r.optimized().medianServerMs());
        for(var side:List.of(r.original(),r.optimized())){
            String key=side==r.original()?"before":"after";
            var out=m.putObject(key);out.set("accessPlan",JSON.valueToTree(side.accessPlan()));
            out.set("rowsExaminedMedian",JSON.valueToTree(side.medianRowsExamined()));out.set("serverMsMedian",JSON.valueToTree(side.medianServerMs()));
            out.set("rounds",JSON.valueToTree(side.measured()));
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
        result.put("mode",compare?"compare":"analyze");var items=(ArrayNode)result.get("items");int exit=0;
        for(int i=0;i<items.size();i++){
            ObjectNode base=(ObjectNode)items.get(i);var t=ranking.rows().get(i).template();
            if(end-System.nanoTime()<=0){skip(base,"BATCH_BUDGET_EXHAUSTED","整批时限已到，不再建立连接。");exit=1;continue;}
            var admission=profile.admit(t,!compare);
            if(admission.rejection()!=null){var why=admission.rejection();skip(base,why.code(),why.message());continue;}
            var checkpoint=new AtomicReference<>(base);
            try{
                ObjectNode measured=WorkloadDeadline.run(end,factory,c->{
                    target(c,profile);
                    if(admission.metadata()!=null){
                        var item=base.deepCopy();
                        try{
                            var hits=(ArrayNode)item.get("findings");
                            for(var f:admission.metadata().inspect(c)){
                                var h=hits.addObject().put("code",f.code()).put("advice",f.recommendation());
                                var locations=h.putArray("locations");
                                for(var e:f.evidence())locations.addObject().put("source","example.query").put("metric",e.metric()).set("span",JSON.valueToTree(e.span()));
                            }
                            item.set("diagnosis",stage("COMPLETED","METADATA_ONLY","已按当前持久表定义审核；未执行写语句。"));
                        }catch(IllegalArgumentException missing){
                            item.set("diagnosis",stage("PARTIAL","METADATA_NOT_CONFIRMED","未能从当前会话的持久表定义证明前提；保留离线诊断。"));
                        }
                        skip(item,"METADATA_ONLY","该审核只检查目标表定义，不生成或执行写语句。");
                        return item;
                    }
                    String sql=t.sample().strip().replaceFirst(";\\s*$","").strip();boolean supported=true;
                    try{GroupedYearComparison.table(sql);}catch(IllegalArgumentException outside){supported=false;}
                    if(compare && supported){
                        var r=GroupedYearComparison.compare(c,sql,admission.prepared(),a->checkpoint.set(diagnosis(base,a,include)));
                        return measure(checkpoint.get().deepCopy(),r,include);
                    }
                    var item=diagnosis(base,admission.prepared().inspect(c),include);checkpoint.set(item);
                    item.set("verification",stage("NOT_ATTEMPTED",compare?"OUTSIDE_COMPARE_WHITELIST":"ANALYZE_ONLY",
                        compare?"结果形态不在执行白名单内；保留计划和已有候选。":"分析模式不运行代表 SQL 或候选。"));
                    return item;
                });
                items.set(i,measured);
                if("RESULT_MISMATCH".equals(measured.at("/verification/reasonCode").asText()))exit=1;
            }catch(TargetRejected e){
                var item=base.deepCopy();skip(item,e.code,e.getMessage());items.set(i,item);exit=1;
            }catch(GroupedYearComparison.Rejected e){
                var item=checkpoint.get().deepCopy();item.set("verification",stage("NOT_ATTEMPTED",e.code,e.getMessage()));items.set(i,item);
            }catch(Exception e){
                var item=checkpoint.get().deepCopy();
                String code=e instanceof SQLTimeoutException?"TIMEOUT":"ONLINE_FAILURE";
                if(!item.has("originalPlan"))skip(item,code,"在线步骤未完成；检查隔离目标、权限和时限。");
                item.set("verification",stage("FAILED",code,"未完成真库验证；不推断结果一致或性能收益。"));
                items.set(i,item);exit=1;
                if(Thread.currentThread().isInterrupted())end=System.nanoTime();
            }
        }
        return exit;
    }
    private static void skip(ObjectNode item,String code,String msg){
        item.set("rewrite",stage("NOT_ATTEMPTED",code,msg));
        item.set("verification",stage("NOT_ATTEMPTED",code,msg));
    }
}
