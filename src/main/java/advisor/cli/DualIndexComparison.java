package advisor.cli;

import advisor.core.*;
import advisor.core.OptimizationCandidates.Choice;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static advisor.cli.WorkloadOnline.JSON;

/** Two isolated snapshots per order. No operator-supplied candidate or DDL. */
final class DualIndexComparison {
    private final Main.Compare cmd;
    private final String schema,url,sql,table,alias;
    private final AutomaticShape.Kind family;
    private final CheckedRowQuery rows;
    private final MysqlAdvisor advisor=new MysqlAdvisor();
    private final List<ObjectNode> orders=new ArrayList<>();
    private final Map<String,Long> timing=new LinkedHashMap<>();
    private long start,stageStart,end;
    private String stage;
    private CloneChecks.Proof baseline;
    private Selection frozen;
    private DualIndexTrials trials;
    private Map<String,Access> firstPlans;

    private DualIndexComparison(Main.Compare cmd)throws Exception{
        this.cmd=cmd;
        schema=cmd.url.substring(cmd.url.lastIndexOf('/')+1);
        url=cmd.url.substring(0,cmd.url.lastIndexOf('/')+1)+cmd.replica;
        if(Files.size(cmd.file)>65536)throw new IllegalArgumentException();
        sql=Files.readString(cmd.file);
        family=cmd.family==null?AutomaticShape.Kind.rows:cmd.family;
        rows=family==AutomaticShape.Kind.rows?CheckedRowQuery.parseAutomatic(sql):null;
        var prepared=advisor.prepareAutomatic(sql,AnalyzeOptions.DEFAULT,family);
        if(prepared.hasQualifiedTable())throw new IllegalArgumentException();
        table=rows!=null?rows.table():prepared.extension().table();
        alias=rows!=null?table:prepared.extension().planAlias();
    }
    private static boolean name(String s){return s!=null && s.matches("[A-Za-z_][A-Za-z0-9_]{0,63}");}
    static int run(Main.Compare cmd){
        if(!cmd.confirmed || !cmd.automatic || !cmd.stdin || !name(cmd.index) || !name(cmd.replica) ||
            cmd.family!=null && cmd.family!=AutomaticShape.Kind.rows && cmd.family!=AutomaticShape.Kind.group2 ||
            !cmd.url.matches("jdbc:mysql://(?:[A-Za-z0-9.-]+|\\[[A-Fa-f0-9:]+\\])(?::[0-9]{1,5})?/[A-Za-z0-9_]{1,64}") ||
            cmd.replica.equalsIgnoreCase(cmd.url.substring(cmd.url.lastIndexOf('/')+1)))return 2;
        ObjectNode root=JSON.createObjectNode();
        int exit=1;
        DualIndexComparison job=null;
        try{
            job=new DualIndexComparison(cmd);
            try(var writer=cmd.save==null?null:java.nio.channels.Channels.newWriter(Files.newByteChannel(cmd.save,
                    Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))),java.nio.charset.StandardCharsets.UTF_8)){
                String password=new BufferedReader(cmd.in).readLine();
                if(password==null)throw new EOFException();
                cmd.err.println("只读对照：两轮最多 72 次样本（A/C 36 次），另有预检、计划与计数，共 120 秒。");
                var report=job.execute(password);
                root.set("dualCompare",report);
                if(writer!=null){
                    var copy=root.deepCopy();
                    var detail=copy.putObject("_private").put("sourceSql",job.sql);
                    if(job.frozen.choice!=null)detail.put("candidateSql",job.frozen.choice.sql());
                    JSON.writerWithDefaultPrettyPrinter().writeValue(writer,copy);
                }
            }
            exit=0;
        }catch(Exception failure){
            var report=root.putObject("dualCompare").put("readVerdict","INCONCLUSIVE").put("comparability","REJECTED");
            report.putArray("reasonCodes").add(reason(failure));
            if(job!=null){
                report.set("rounds",JSON.valueToTree(job.orders));
                report.put("resultEquality","UNVERIFIED").put("writeCost","UNKNOWN");
                var partial=report.putObject("timing");
                for(String step:List.of("connection","metadata","planning","selection","measurement","cleanup"))
                    partial.putNull(step+"Ms");
                synchronized(job){
                    job.timing.forEach((k,v)->partial.put(k+"Ms",v/1e6));
                    if(job.start!=0)partial.put("totalMs",(System.nanoTime()-job.start)/1e6);
                }
            }
            report.put("nextStep","核对隔离只读授权、结构、输入、预算及输出路径；不据此部署。");
        }
        if(cmd.format==Main.Format.json)cmd.out.println(root);
        else{
            var r=(ObjectNode)root.get("dualCompare");
            cmd.out.println(r.path("readVerdict").asText()+" "+r.path("reasonCodes")+" "+r.path("nextStep").asText());
            cmd.out.println(r.toPrettyString());
        }
        return exit;
    }
    private static String reason(Exception e){
        if(e instanceof CloneChecks.Rejected || e instanceof DualIndexTrials.Rejected)return e.getMessage();
        if(e instanceof GroupedYearComparison.Rejected r)return r.code;
        if(e instanceof WorkloadOnline.TargetRejected t)return t.code;
        if(e instanceof WorkloadDeadline.CleanupFailure)return "CLEANUP_FAILED";
        if(e instanceof SQLTimeoutException || e instanceof SQLException s && s.getErrorCode()==3024)return "TIMEOUT";
        if(e instanceof IOException)return "INPUT_OR_REPORT_FAILURE";
        if(e instanceof UnboundParameterException)return "UNBOUND_PARAMETER";
        if(e instanceof IllegalArgumentException)return "SOURCE_OUTSIDE_COMPARE_SHAPE";
        return "ONLINE_FAILURE";
    }
    private synchronized void phase(String next){
        long now=System.nanoTime();
        if(stage!=null)timing.merge(stage,now-stageStart,Long::sum);
        stage=next;stageStart=now;
    }
    private ObjectNode execute(String password)throws Exception{
        start=System.nanoTime();end=start+TimeUnit.SECONDS.toNanos(120);
        trials=new DualIndexTrials(end);
        for(boolean reverse:List.of(false,true)){
            phase("connection");
            var cells=WorkloadDeadline.pair(end,()->cmd.connector.open(cmd.url,cmd.user,password),
                    ()->cmd.connector.open(url,cmd.user,password),(a,b)->round(a,b,reverse));
            orders.add(cells);
        }
        phase(null);
        boolean four=frozen.choice!=null;
        var result=DualIndexTrials.decision(four?"ABCD":"AC",orders);
        result.put("scope",four?"REWRITE_AND_INDEX":"INDEX_ON_ORIGINAL").put("comparability","OBSERVATION_ONLY")
            .put("resultEquality","MATCH").put("datasetEquality","UNVERIFIED").put("dataCheck","RESULT_ONLY")
            .put("writeCost","UNKNOWN").put("rewriteStatus",frozen.status).put("plannedExecutions",four?72:36)
            .put("actualExecutions",trials.executions()).put("selectionExecutions",0).put("executionLimit",72)
            .put("counterSource","performance_schema.events_statements_history").put("timeoutSeconds",120)
            .put("limitations","仅本次副本观测；结果相同不证明数据分布相同，也不证明索引因果或生产收益。");
        result.putObject("checks").put("identity","MATCH").put("session","MATCH").put("indexDelta","EXPECTED").put("plans","STABLE");
        var reasons=result.putArray("reasonCodes");
        if(!four)reasons.add(frozen.status);
        if(result.has("reasonCode"))reasons.add(result.path("reasonCode").asText());
        boolean missing=orders.stream().flatMap(o->o.findValues("rounds").stream())
            .anyMatch(rs->{for(var r:rs)if(!r.hasNonNull("serverMs")||!r.hasNonNull("rowsExamined"))return true;return false;});
        if(missing)reasons.add("INCOMPLETE_COUNTERS");
        if(four){
            var edits=result.putArray("edits");
            for(var edit:frozen.choice.edits){
                var row=edits.addObject().put("rule",edit.rule()).put("block",edit.blockId());
                if(edit.span()!=null)row.put("start",edit.span().start()).put("end",edit.span().end());
            }
        }
        result.put("nextStep",(missing?"核对 performance_schema.events_statements_history 的 SELECT 权限和 consumer。":"请在代表性数据上复核读性能和写入成本。")
            +(four && cmd.save==null?"使用 --save-json 新文件私存改写 SQL。":""));
        result.set("rounds",JSON.valueToTree(orders));
        var times=result.putObject("timing");
        timing.forEach((k,v)->times.put(k+"Ms",v/1e6));
        times.put("dataCheckMs",trials.dataCheckNs()/1e6).put("totalMs",(System.nanoTime()-start)/1e6);
        return result;
    }
    private static void begin(Connection c)throws SQLException{
        try(var s=c.createStatement()){
            s.execute("SET SESSION sql_select_limit=10001");
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
        }
    }
    private static void rollback(Connection c)throws SQLException{
        try(var s=c.createStatement()){s.execute("ROLLBACK");}
        catch(SQLException e){throw new WorkloadDeadline.CleanupFailure();}
    }
    private ObjectNode round(Connection a,Connection b,boolean reverse)throws Exception{
        phase("metadata");
        WorkloadOnline.target(a,new WorkloadTarget(cmd.url,cmd.user,schema,Map.of()));
        WorkloadOnline.target(b,new WorkloadTarget(url,cmd.user,cmd.replica,Map.of()));
        begin(a);
        try{
            begin(b);
            try{return compare(a,b,reverse);}
            finally{phase("cleanup");rollback(b);}
        }finally{rollback(a);}
    }
    private CloneChecks.Proof check(Connection a,Connection b)throws SQLException{
        return CloneChecks.check(a,b,schema,cmd.replica,table,cmd.index);
    }
    private ObjectNode compare(Connection a,Connection b,boolean reverse)throws Exception{
        var proof=check(a,b);
        if(reverse && (!proof.sameBaseline(baseline) || Set.of(baseline.baseId(),baseline.indexedId()).contains(proof.baseId())
                || Set.of(baseline.baseId(),baseline.indexedId()).contains(proof.indexedId())))throw reject("TARGET_IDENTITY_MISMATCH");
        baseline=proof;
        phase("planning");
        var left=issue(a);var right=issue(b);
        phase("selection");
        var selected=select(left,right,proof.firstColumn());
        if(reverse && !selected.equals(frozen))throw reject("CANDIDATE_DRIFT");
        frozen=selected;
        var plans=plans(left,right,false);
        if(reverse && !plans.equals(firstPlans))throw reject("PLAN_CHANGED");
        firstPlans=plans;
        var cells=JSON.createObjectNode().put("order",reverse?"K1_K0":"K0_K1");
        plans.forEach((label,p)->p.publish(cells.putObject(label)));
        phase("measurement");
        var queries=selected.choice==null?List.of(left.sql.getFirst()):List.of(left.sql.getFirst(),selected.choice.sql);
        if(reverse)trials.measure(b,true,queries,cells);
        trials.measure(a,false,queries,cells);
        if(!reverse)trials.measure(b,true,queries,cells);
        phase("planning");
        if(!plans.equals(plans(left,right,true)))throw reject("PLAN_CHANGED");
        phase("metadata");
        if(!proof.equals(check(a,b)))throw reject("SESSION_MISMATCH");
        return cells;
    }
    private record Candidate(String sql,List<OptimizationCandidates.Edit> edits){}
    private record Selection(Candidate choice,String status){}
    private record Side(Connection connection,MysqlAdvisor.PreparedAnalysis handle,String plan,List<String> sql,Map<Candidate,Choice> choices){}
    private Side issue(Connection c)throws Exception{
        var handle=advisor.prepareAutomatic(sql,AnalyzeOptions.DEFAULT,family);
        try(var s=c.createStatement()){
            var analysis=AutomaticComparison.prove(c,s,rows,handle).analysis();
            var choices=analysis.alternatives().choices();
            var statements=AutomaticComparison.admitted(c,rows,sql,choices);
            var targets=new LinkedHashMap<Candidate,Choice>();
            for(int i=0;i<choices.size();i++)targets.put(new Candidate(statements.get(i+1),choices.get(i).edits()),choices.get(i));
            return new Side(c,handle,analysis.baseline().originalPlanJson(),statements,targets);
        }
    }
    private Selection select(Side left,Side right,String column)throws SQLException{
        var common=new LinkedHashSet<>(left.choices.keySet());
        common.retainAll(right.choices.keySet());
        if(common.isEmpty())return new Selection(null,left.choices.isEmpty() && right.choices.isEmpty()?"NO_SAFE_REWRITE":"CANDIDATE_NOT_SHARED");
        if(common.size()==1)return new Selection(common.iterator().next(),"SHARED");
        Candidate best=null;
        for(var q:common){
            if(!generated(right,q,true).selected)continue;
            if(best!=null || !right.handle.editsColumn(right.choices.get(q),column))return new Selection(null,"MULTIPLE_CANDIDATES");
            best=q;
        }
        return new Selection(best,best==null?"MULTIPLE_CANDIDATES":"INDEX_RELATED");
    }
    private Access generated(Side side,Candidate q,boolean indexed)throws SQLException{
        return access(side.handle.explainGenerated(side.connection,q.sql),indexed);
    }
    private String repeat(Side side)throws SQLException{
        // Reuse the exact admitted tree (group2 is not in verify's grammar).
        try(var s=side.connection.createStatement();var r=s.executeQuery(side.handle.ordinaryExplainSql())){
            if(!r.next())throw reject("PLAN_UNSUPPORTED");
            return r.getString(1);
        }
    }
    private Map<String,Access> plans(Side left,Side right,boolean after)throws SQLException{
        var plans=new LinkedHashMap<String,Access>();
        plans.put("A",access(after?repeat(left):left.plan,false));
        if(frozen.choice!=null)plans.put("B",generated(left,frozen.choice,false));
        plans.put("C",access(after?repeat(right):right.plan,true));
        if(frozen.choice!=null)plans.put("D",generated(right,frozen.choice,true));
        return plans;
    }
    private static DualIndexTrials.Rejected reject(String code){return new DualIndexTrials.Rejected(code);}
    private record Access(String path,String type,String key,boolean selected,Long estimate){
        void publish(ObjectNode cell){
            cell.put("selectedNewKey",selected);
            cell.putArray("plan").addObject().put("path",path).put("access",type)
                .put("indexRole",selected?"NEW":key.isEmpty()?"NONE":"EXISTING").put("estimatedRowsPerScan",estimate);
        }
        public boolean equals(Object other){return other instanceof Access a && path.equals(a.path) && type.equals(a.type) && key.equals(a.key) && selected==a.selected;}
        public int hashCode(){return Objects.hash(path,type,key,selected);}
    }
    private Access access(String json,boolean indexed)throws SQLException{
        var nodes=advisor.parseExplain(json).tableAccesses();
        if(nodes.size()!=1)throw reject("PLAN_UNSUPPORTED");
        var n=nodes.getFirst();
        if(!n.table().filter(alias::equals).isPresent())throw reject("PLAN_UNSUPPORTED");
        var key=n.chosenKey().orElse("");
        return new Access(n.path(),n.accessType().orElse("UNKNOWN"),key,indexed && cmd.index.equals(key),n.estimatedRows().map(Number::longValue).orElse(null));
    }
}
