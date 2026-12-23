package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.io.PrintWriter;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static advisor.cli.GroupedYearComparison.*;
import static advisor.cli.WorkloadOnline.JSON;

/** Called only after the owned connection has passed the isolated target checks. */
final class AutomaticComparison {
    private AutomaticComparison(){}

    static int single(String sql,String url,String user,VerificationConnectionFactory factory,PrintWriter out,
                      Main.Format format,Path save,AutomaticShape.Kind family)throws Exception{
        var start=JSON.createObjectNode();
        start.putArray("findings");
        var checkpoint=new AtomicReference<>(start);
        ObjectNode item;
        int exit=0;
        if(save!=null && Files.exists(save))throw new FileAlreadyExistsException(save.toString());
        try{
            var source=family==AutomaticShape.Kind.rows?CheckedRowQuery.parseAutomatic(sql):null;
            var prepared=new MysqlAdvisor().prepareAutomatic(sql,AnalyzeOptions.DEFAULT,family);
            var target=new WorkloadTarget(url,user,url.substring(url.lastIndexOf('/')+1),Map.of());
            item=WorkloadDeadline.run(System.nanoTime()+TimeUnit.SECONDS.toNanos(120),factory,c->{
                WorkloadOnline.target(c,target);
                return run(c,source,sql,prepared,true,true,checkpoint,family);
            },null,family.expanded());
            if(item.at("/verification/reasonCode").asText().equals("RESULT_MISMATCH"))exit=1;
        }catch(Exception failure){
            exit=1;
            item=checkpoint.get().deepCopy();
            String code=failure instanceof WorkloadOnline.TargetRejected t?t.code:
                    failure instanceof Rejected r?r.code:failure instanceof SQLTimeoutException || failure instanceof SQLException se && se.getErrorCode()==3024?"TIMEOUT":
                    failure instanceof SQLWarning?"RESULT_WARNING":
                    failure instanceof BudgetExceeded?"RESULT_BUDGET_EXCEEDED":
                    failure instanceof UnboundParameterException?"UNBOUND_PARAMETER":
                    failure instanceof IllegalArgumentException?"SOURCE_OUTSIDE_COMPARE_SHAPE":"ONLINE_FAILURE";
            String detail=failure instanceof Rejected || failure instanceof WorkloadOnline.TargetRejected || failure instanceof AutomaticShape.Invalid?
                    failure.getMessage():"无法验证；请核对只读授权、输入列投影、完整参数和执行预算。";
            if(failure instanceof ExplainRejectedException explain && !code.equals("TIMEOUT")){
                code=explain.permissionDenied()?"EXPLAIN_PERMISSION_DENIED":"EXPLAIN_SERVER_REJECTED";
                detail=explain.permissionDenied()?"服务器拒绝读取普通执行计划所需的权限。":"服务器拒绝了普通 EXPLAIN；未取得该计划。";
            }
            AutomaticReport.decline(item,code,detail);
            item.set("verification",WorkloadOnline.stage("FAILED",code,detail));
            String why=failure instanceof AutomaticShape.Invalid bad?bad.detailCode():failure instanceof Rejected r?r.detailCode:null;
            if(why!=null)item.withObjectProperty("verification").put("detailCode",why);
        }
        item.put("sql",sql);
        if(save!=null){
            var permissions=java.nio.file.attribute.PosixFilePermissions.fromString("rw-------");
            try(var ch=Files.newByteChannel(save,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE),
                    java.nio.file.attribute.PosixFilePermissions.asFileAttribute(permissions));
                var writer=java.nio.channels.Channels.newWriter(ch,java.nio.charset.StandardCharsets.UTF_8)){
                JSON.writerWithDefaultPrettyPrinter().writeValue(writer,item);
            }
        }
        if(restricted(family))item=AutomaticReport.publicSample(item);
        else if(family.business())item.remove(List.of("sql","_private"));
        if(format==Main.Format.json)out.println(JSON.writeValueAsString(item));
        else{
            AutomaticReport.print(item,out,!family.business() && !restricted(family));
            if(!family.business() && !restricted(family))out.println("原 SQL："+sql);
            for(var f:item.path("findings"))out.println(f.path("code").asText()+" "+f.path("advice").asText()+" "+f.path("locations"));
            for(var index:item.path("indexSuggestions"))out.println("索引建议（未执行）："+index);
        }
        return exit;
    }

    static ObjectNode run(Connection c,CheckedRowQuery source,String sql,MysqlAdvisor.PreparedAnalysis prepared,
                          boolean compare,boolean include,AtomicReference<ObjectNode> checkpoint,AutomaticShape.Kind family)throws Exception{
        if(!compare)return AutomaticReport.planned(checkpoint.get(),prepared.inspectAutomatic(c,false),include);
        try(var s=c.createStatement()){
            s.setQueryTimeout(family.expanded()?5:6);
            s.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            try{
                var plan=planInSnapshot(c,s,source,sql,prepared,include,checkpoint);
                return plan==null?checkpoint.get():compareInSnapshot(s,plan,checkpoint,restricted(family));
            }finally{s.execute("ROLLBACK");}
        }
    }

    static boolean restricted(AutomaticShape.Kind family){
        return family!=null && (family.expanded() || family==AutomaticShape.Kind.group2 || family==AutomaticShape.Kind.page2);
    }
    record Plan(ObjectNode item,List<String> queries,boolean ordered){}
    static Plan planInSnapshot(Connection c,Statement s,CheckedRowQuery source,String sql,MysqlAdvisor.PreparedAnalysis prepared,
                               boolean include,AtomicReference<ObjectNode> checkpoint)throws Exception{
        var proof=prove(c,s,source,prepared);
        var analysis=proof.analysis();
        boolean ordered=proof.ordered(),valid=proof.valid();
        String date=proof.date();
        var item=AutomaticReport.planned(checkpoint.get(),analysis,include);
        var opt=(ObjectNode)item.get("optimization");
        if(ordered)opt.put("comparison","TYPED_ORDERED_ROWS");
        if(date!=null)opt.put("dateIntegrity",valid?"SNAPSHOT_CHECKED":"INVALID_OR_UNPROVEN");
        checkpoint.set(item.deepCopy());
        var choices=analysis.alternatives().choices();
        if(choices.isEmpty())return null;
        var queries=admitted(c,source,sql,choices);
        String before=analysis.baseline().originalPlanJson();
        boolean expanded=prepared.extension()!=null && prepared.extension().expanded();
        if(expanded)AutomaticReport.annotate(item.get("originalPlan"),JSON.readTree(before));
        for(int i=1;i<queries.size();i++){
            String after=prepared.explainGenerated(c,queries.get(i));
            var diff=new MysqlAdvisor().comparePlans(before,after);
            var row=(ObjectNode)opt.path("candidates").get(i-1);
            row.put("admitted",true).put("pairing",diff.mode().name()).put("pairingReason",diff.reason());
            row.set("accessPlan",WorkloadOnline.accesses(after));
            if(expanded){
                AutomaticReport.annotate(row.get("accessPlan"),JSON.readTree(after));
                AutomaticReport.explainAccess(item.get("originalPlan"),row,diff.mode());
            }
            if(include)item.withObjectProperty("_private").withArray("optimizedPlans").add(JSON.readTree(after));
        }
        checkpoint.set(item.deepCopy());
        return new Plan(item,List.copyOf(queries),ordered);
    }
    static ObjectNode compareInSnapshot(Statement s,Plan plan,AtomicReference<ObjectNode> checkpoint,
                                        boolean suppressEmpty)throws SQLException{
        var queries=plan.queries();var item=plan.item();boolean ordered=plan.ordered();
        // One extra row detects overflow. Never compare a truncated 10,000-row result.
        s.execute("SET SESSION sql_select_limit=10001");
        var trials=AutomaticTrials.run(queries.size()-1,i->GroupedYearComparison.run(s,queries.get(i),r->{
            var rows=projectedRows(r,ordered);
            if(r.getWarnings()!=null || s.getWarnings()!=null)throw new SQLWarning("校验查询产生警告");
            return rows;
        }),progress->{
            var snapshot=item.deepCopy();
            AutomaticReport.partial(snapshot,progress);
            checkpoint.set(snapshot);
        });
        AutomaticReport.measured(item,trials,suppressEmpty);
        return item;
    }

    // Preserve source positions during diagnosis; normalize only after full input admission.
    private static String statement(String sql){return sql.strip().replaceFirst(";$","").stripTrailing();}

    // Identifiers have already passed SelectGuard.id; no user-provided expression is interpolated.
    static boolean validDates(Statement s,String table,String date)throws SQLException{
        String col="`"+date+"`";
        String query="SELECT 1 FROM `"+table+"` WHERE "+col+" IS NOT NULL AND ("+
                "YEAR("+col+") < 1000 OR MONTH("+col+") = 0 OR DAYOFMONTH("+col+") = 0 OR "+
                "LAST_DAY("+col+") IS NULL OR DAYOFMONTH("+col+") > DAYOFMONTH(LAST_DAY("+col+"))) LIMIT 1";
        try(var result=s.executeQuery(query)){
            return !result.next() && result.getWarnings()==null && s.getWarnings()==null;
        }
    }

    record Proof(MysqlAdvisor.AutomaticAnalysis analysis,boolean ordered,boolean valid,String date){}
    static Proof prove(Connection c,Statement s,CheckedRowQuery source,MysqlAdvisor.PreparedAnalysis prepared)throws Exception{
        var extension=prepared.extension();
        if(extension!=null){
            var issue=extension.confirmationIssue(c);
            if(issue!=null)throw new Rejected("SHAPE_PROOF_MISSING",issue.advice(),issue.name());
        }
        if(extension==null && !source.confirm(c))throw new Rejected("BOUNDED_TABLE_NOT_CONFIRMED","未确认有界列类型、DATETIME 或持久 InnoDB 表。");
        String date=extension!=null?extension.dateColumn():source.dateColumn();
        boolean ordered=extension!=null && extension.ordered();
        boolean valid=date!=null && validDates(s,extension!=null?extension.dateTable():source.table(),date);
        var analysis=prepared.inspectAutomatic(c,valid);
        return new Proof(analysis,ordered,valid,date);
    }
    static List<String> admitted(Connection c,CheckedRowQuery source,String sql,List<OptimizationCandidates.Choice> choices)throws Exception{
        var queries=new ArrayList<String>();
        queries.add(statement(sql));
        for(var choice:choices){
            if(source==null){
                queries.add(statement(choice.sql()));
                continue;
            }
            CheckedRowQuery checked;
            try{checked=CheckedRowQuery.parseAutomatic(choice.sql());}
            catch(IllegalArgumentException bad){throw new Rejected("CANDIDATE_OUTSIDE_COMPARE_SHAPE","生成物未通过独立准入，不运行样本或候选。");}
            if(!source.table().equals(checked.table()) || !checked.confirm(c))
                throw new Rejected("CANDIDATE_TABLE_NOT_CONFIRMED","未确认候选所属表和类型。");
            queries.add(statement(choice.sql()));
        }
        return queries;
    }
}
