package advisor.cli;

import advisor.core.*;
import java.sql.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;

record WorkloadSampling(int rows,double minPercent,boolean fixedUnique,boolean fixedOverBudget){
    static final int MAX_ROWS=4096;
    WorkloadSampling(int rows,double minPercent){this(rows,minPercent,false,false);}
    private static final ObjectMapper JSON=new ObjectMapper();
    WorkloadSampling{
        if(rows<1||rows>MAX_ROWS||!Double.isFinite(minPercent)||minPercent<0||minPercent>100)throw new IllegalArgumentException();
    }
    static ObjectNode summary(SampledIndexes result,int limit,double threshold){
        var node=JSON.createObjectNode().put("maxRowsPerTable",limit).put("minDistinctPercent",threshold)
                .put("reasonCode",!result.warnings().isEmpty()?"PARTIAL":result.samples().isEmpty()&&result.uniqueColumns().isEmpty()&&result.fixedNullableAssumptions().isEmpty()?"NO_SAMPLING_EVIDENCE":"SAMPLED");
        if(result.aggregateRequests()!=null)node.put("aggregateRequests",result.aggregateRequests());
        var assumed=node.putArray("fixedPolicyAssumptions");
        for(var col:result.fixedNullableAssumptions())assumed.addObject().put("table",col.table()).put("column",col.column())
                .put("rankingPercent",100).put("basis","SOAR_C12AE96_NULLABLE_SINGLE_UNIQUE").put("measured",false);
        for(var col:result.fixedRowAssumptions())assumed.addObject().put("table",col.table()).put("column",col.column())
                .put("rankingPercent",50).put("basis","SOAR_C12AE96_OVER_MAX_TOTAL_ROWS").put("measured",false);
        var counts=node.putArray("counts");
        for(var c:result.samples())counts.addObject().put("table",c.table()).put("column",c.column()).put("rows",c.rows())
                .put("distinctNonNull",c.distinctNonNull()).put("percent",c.percent());
        node.set("uniqueColumns",JSON.valueToTree(result.uniqueColumns()));node.set("warnings",JSON.valueToTree(result.warnings()));
        return node;
    }
    void capture(ObjectNode item,Connection c,String sql,boolean mutation,String db,WorkloadSettings settings)throws SQLException{
        boolean guarded=settings.samplingCap()!=null;
        int effective=guarded?settings.samplingCap().min(java.math.BigInteger.valueOf(rows)).intValueExact():rows;
        if(effective==0){
            item.putObject("indexSample").put("reasonCode","ROW_BUDGET_DISABLED")
                .put("maxRowsPerTable",0).put("minDistinctPercent",minPercent)
                .put("aggregateRequests",0).put("rowGuardRequests",0)
                .put("explanation","max-total-rows 为 0，不启动采样事务或计算散粒度。");
            return;
        }
        try(var st=c.createStatement()){
            st.setQueryTimeout(5);
            st.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            try{
                var guard=!guarded?SampledIndexes.RowGuard.NONE:fixedOverBudget?
                    SampledIndexes.RowGuard.SOAR_HALF:SampledIndexes.RowGuard.SKIP_OVERSIZED;
                var result=new MysqlAdvisor().sampleOnIsolatedSnapshot(c,sql,mutation,settings.index(),effective,minPercent,fixedUnique,guard);
                var observation=summary(result,effective,minPercent);
                if(guarded)observation.put("rowGuardRequests",result.rowGuardRequests());
                var holder=JSON.createObjectNode();WorkloadIndexAdvice.catalog(holder,c,db,result.indexCandidates(),settings.ddl().indexPrefix());
                observation.set("rankedAdvice",holder.get("catalogIndexAdvice"));item.set("indexSample",observation);
            }catch(IllegalArgumentException unavailable){
                item.putObject("indexSample").put("reasonCode","SAMPLING_SHAPE_OR_BUDGET_UNSUPPORTED");
            }finally{st.execute("ROLLBACK");}
        }
    }
}
