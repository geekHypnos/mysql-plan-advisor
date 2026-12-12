package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.io.*;
import java.util.*;

final class WorkloadOrderedDdl {
    static ObjectNode review(Path path,boolean merge,boolean consent,boolean include,Path probe,AnalyzeOptions options)throws IOException{
        return review(path,merge,consent,include,probe,options,null,false,false);
    }
    static ObjectNode review(Path path,boolean merge,boolean consent,boolean include,Path probe,AnalyzeOptions options,String scratchVersion,boolean independentTargets,boolean fixedPolicy)throws IOException{
        var json=new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        var batch=json.createObjectNode();var hits=batch.putArray("findings");
        if(path==null){batch.putObject("rewrite").put("reasonCode","ORDERED_SOURCE_REQUIRED");return batch;}
        byte[] bytes;
        try(var in=Files.newInputStream(path)){bytes=in.readNBytes(1048577);}
        if(bytes.length>1048576)throw new IOException("oversize");
        var arr=json.readTree(bytes);
        if(arr==null||!arr.isArray()||arr.size()>128)throw new IOException("expected array");
        var rows=new ArrayList<String>();
        for(var n:arr){if(!n.isTextual())throw new IOException("expected DDL");rows.add(n.textValue());}
        OrderedDdlReview review;
        if(probe==null){
            try{review=new MysqlAdvisor().reviewOrderedDdl(rows,merge,consent);}
            catch(IllegalArgumentException|net.sf.jsqlparser.parser.TokenMgrException unsupported){
                // Only this explicit, bounded scratch route has a server syntax oracle. Never label an
                // unrecognized local dialect a MySQL syntax error, or run a partially admitted script.
                if(scratchVersion==null||merge||rows.isEmpty()||rows.size()>32||!rows.stream().allMatch(ScratchDdl::allowed))throw unsupported;
                batch.put("source","ordered-ddl").put("statementCount",rows.size()).put("staticReviewReason","LOCAL_DDL_NOT_PARSED");
                batch.set("scratchBuild",ScratchDdl.run(scratchVersion,rows));
                return batch;
            }
        }
        else{
            byte[] raw;try(var in=Files.newInputStream(probe)){raw=in.readNBytes(65537);}
            if(raw.length>65536)throw new IOException("oversize probe");
            var strict=json.copy().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            var obj=strict.readTree(raw);
            if(obj==null||!obj.isObject()||obj.size()!=2||!obj.path("afterStatement").isIntegralNumber()
                    ||!obj.path("afterStatement").canConvertToInt()||!obj.path("query").isTextual())throw new IOException("bad probe");
            var inspected=new OrderedIndexProbe(obj.get("afterStatement").intValue(),obj.get("query").textValue(),options).reviewBatch(rows,merge,consent);
            review=inspected.ddl();var r=inspected.probe();
            var n=batch.putObject("indexProbe").put("afterStatement",r.afterStatement()).put("reasonCode",r.reasonCode())
                .put("basis","CONDITIONAL_DECLARED_SCHEMA").put("executed",false);
            if(r.stoppedAt()!=null)n.put("stoppedAt",r.stoppedAt());
            if(r.correspondingMysqlErrno()!=null)n.put("correspondingMysqlErrno",r.correspondingMysqlErrno().intValue())
                    .put("upstreamCode",r.correspondingMysqlErrno()==1061?"IDX.001":"ERR.001").put("observedServerError",false);
            n.set("candidates",json.valueToTree(r.candidates()));
        }
        batch.put("source","ordered-ddl").put("statementCount",rows.size());
        for(var hit:fixedPolicy?review.fixedRepeated():review.repeated()){
            var f=hits.addObject().put("code","ALT.002").put("basis","ORDERED_TARGET_LOCATIONS").put("target",hit.target());if(fixedPolicy)f.put("advice","固定版按小写库表名计数；请核对实际表身份与 DDL 顺序，计数不授权合并。");
            var loc=f.putArray("locations");
            for(var l:hit.locations())loc.addObject().put("source","ordered-ddl").put("statementIndex",l.statementIndex()).set("span",json.valueToTree(l.span()));
        }
        var history=batch.putObject("indexNameHistory").put("basis","DECLARED_DDL_IF_PRIOR_STEPS_SUCCEED").put("executed",false);
        var steps=history.putArray("steps");
        for(var step:review.indexNameHistory()){
            var row=steps.addObject().put("statementIndex",step.statementIndex()).put("reasonCode",step.reasonCode());
            if(step.table()!=null)row.put("table",step.table());
            if(step.indexName()!=null)row.put("indexName",step.indexName());
            if(step.reasonCode().equals("DUPLICATE_INDEX_NAME")){
                row.put("upstreamCode","IDX.001").put("upstreamLevel","L2").put("correspondingMysqlErrno",1061);
                var loc=row.putObject("location").put("source","ordered-ddl").put("statementIndex",step.statementIndex());
                loc.set("span",json.valueToTree(step.span()));
            }
        }
        var outcome=batch.putObject("rewrite").put("rule","mergealter").put("reasonCode",review.reasonCode());
        review.candidate().ifPresent(c->{
            outcome.put("kind","SEMANTICS_CHANGE_PREVIEW").put("executableDisplay",false).put("maskedSql",WorkloadOnline.masked(c.candidateSql()));
            outcome.set("preconditions",json.valueToTree(c.preconditions()));
            if(include)batch.putObject("_private").put("candidateSql",c.candidateSql());
        });
        if(independentTargets && rows.size()>1 &&
                Set.of("MULTIPLE_TARGETS_NOT_REGROUPED","NO_REPEATED_TARGET").contains(review.reasonCode())){
            // Every row has already passed ordered single-statement admission. Preserve the
            // boundaries and generate the entire batch before publishing any group.
            var batchSql=new StringJoiner(";\n");
            for(String row:rows){
                String sql=row.stripTrailing();
                batchSql.add(sql.endsWith(";")?sql.substring(0,sql.length()-1):sql);
            }
            try{
                var candidates=new MysqlAdvisor().mergeAlterByTable(batchSql.toString(),true);
                outcome.put("reasonCode","CANDIDATE_GENERATED").put("kind","SEMANTICS_CHANGE_PREVIEW").put("executableDisplay",false);
                var groups=outcome.putArray("groups");
                var full=include?batch.putObject("_private").putArray("candidateSql"):null;
                for(var c:candidates){
                    var group=groups.addObject().put("maskedSql",WorkloadOnline.masked(c.candidateSql()));
                    group.set("preconditions",json.valueToTree(c.preconditions()));
                    if(full!=null)full.add(c.candidateSql());
                }
            }catch(IllegalArgumentException unsupported){
                outcome.put("reasonCode","DDL_GROUPING_REFUSED").put("detail",groupingReason(unsupported));
            }
        }
        if(scratchVersion!=null)batch.set("scratchBuild",ScratchDdl.run(scratchVersion,rows));
        return batch;
    }
    private static String groupingReason(IllegalArgumentException failure){
        String message=Objects.toString(failure.getMessage(),"");
        if(message.contains("不能区分目标表"))return "AMBIGUOUS_TABLE_IDENTITY";
        if(message.contains("依赖")||message.contains("重复"))return "DDL_DEPENDENCY_OR_CONFLICT";
        return "DDL_FORM_OR_POLICY_NOT_MERGEABLE";
    }
}
