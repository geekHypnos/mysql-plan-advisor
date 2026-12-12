package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.util.concurrent.atomic.AtomicReference;

/** Execute only an actual selected row-preserving candidate on a confirmed read-only snapshot. */
final class ExplicitRewriteComparison {
    static ObjectNode run(Connection c,int itemIndex,String sql,CheckedRowQuery source,MysqlAdvisor.PreparedAnalysis prepared,
                          WorkloadRewrites rules,boolean include,boolean profile,AtomicReference<ObjectNode> checkpoint)throws Exception{
        try(var s=c.createStatement()){
            s.setQueryTimeout(6);
            s.execute("SET SESSION max_execution_time=5000");
            s.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            try{
                if(!source.confirm(c))throw reject("BOUNDED_TABLE_NOT_CONFIRMED","未确认普通 InnoDB 持久表及所用列的有界类型；未执行代表查询。");
                var analysis=prepared.inspect(c);
                var item=WorkloadOnline.diagnosis(checkpoint.get(),analysis,include);checkpoint.set(item.deepCopy());
                var candidate=rules.preview(item,sql,include,c);checkpoint.set(item.deepCopy());
                if(candidate==null)throw reject("NO_SELECTED_REWRITE","指定规则未生成候选；见 rewriteSteps，未执行查询。");
                if(!candidate.kind().equals("PENDING_VALIDATION"))
                    throw reject(candidate.kind(), "格式化、语义改变或仅访问路径预览不进入等价实测。");
                String after=candidate.sql().strip().replaceFirst(";\\s*$","").strip();
                if(after.equals(sql))throw reject("UNCHANGED_SQL","候选与原 SQL 文本相同，不作性能比较。");
                CheckedRowQuery checked;
                try{checked=CheckedRowQuery.parse(after);}catch(IllegalArgumentException bad){throw reject("CANDIDATE_OUTSIDE_COMPARE_SHAPE","候选不属于受限行投影，不执行任一侧。");}
                if(!source.table().equals(checked.table())||!checked.confirm(c))
                    throw reject("CANDIDATE_TABLE_NOT_CONFIRMED","未证明候选使用同一持久表及有界列。");
                var r=GroupedYearComparison.measure(s,sql,after,analysis.originalPlanJson(),analysis.report(),GroupedYearComparison::projectedRows,
                        profile?p->{item.set("profiling",p);checkpoint.set(item.deepCopy());}:null);
                WorkloadOnline.measure(item,r,include);
                var m=(ObjectNode)item.path("measurement");m.remove("resultGroups");
                m.put("resultRows",r.groups()).put("candidatePath","$.items["+itemIndex+"].candidates["+candidate.candidateIndex()+"]")
                        .put("comparison","COLUMN_LABEL_TYPE_AND_UNORDERED_ROW_MULTISET");
                return item;
            }finally{s.execute("ROLLBACK");}
        }
    }
    static GroupedYearComparison.Rejected reject(String code,String msg){return new GroupedYearComparison.Rejected(code,msg);}
}
