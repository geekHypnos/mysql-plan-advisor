package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.*;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;

/** Opt-in, isolated benchmark for a bounded result shape, not a general SELECT executor. */
final class GroupedYearComparison {
    private static final String ID="([A-Za-z_][A-Za-z_0-9]*)";
    private static final Pattern SHAPE=Pattern.compile("(?i)SELECT\\s+"+ID+"\\s*,\\s*COUNT\\s*\\(\\s*\\*\\s*\\)\\s+FROM\\s+"+ID+"\\s+WHERE\\s+YEAR\\s*\\(\\s*"+ID+"\\s*\\)\\s*=\\s*[0-9]{4}\\s+GROUP\\s+BY\\s+\\1\\s*");
    static String table(String sql){
        var m=SHAPE.matcher(sql);
        if(!m.matches())throw new IllegalArgumentException("Only a single-table grouped YEAR predicate is supported");
        return m.group(2);
    }
    record Run(Long rowsExamined,Double serverMs,String reasonCode){}
    static final String SOURCE="performance_schema.events_statements_history";
    static final String COUNTER_TEXT="计数来源："+SOURCE+"；语句级 ROWS_EXAMINED（行/次）、TIMER_WAIT（皮秒换算为 ms/次），非计划估算或迭代器行数。预热 1 对后从改写 SQL 开始交错测量，按指标取中位数。";
    record Metric(String column,String sourceUnit,String unit){}
    static final Map<String,Metric> METRICS=Map.of(
            "rowsExamined",new Metric("ROWS_EXAMINED","rows","rows/statement"),
            "serverMs",new Metric("TIMER_WAIT","ps","ms/statement"));
    record Counters(String status,long rowsExaminedSamples,long serverMsSamples,List<String> reasons){}
    record Side(String sql,Object accessPlan,Object fullPlan,List<Run> measured,Double medianRowsExamined,Double medianServerMs){
        @JsonProperty public Counters counters(){
            long rows=measured.stream().filter(r->r.rowsExamined()!=null).count();
            long times=measured.stream().filter(r->r.serverMs()!=null).count();
            String status=rows+times==0?"UNAVAILABLE":rows==measured.size() && times==measured.size()?"COMPLETE":"PARTIAL";
            return new Counters(status,rows,times,measured.stream().map(Run::reasonCode).filter(Objects::nonNull).distinct().toList());
        }
    }
    record Report(AnalysisReport diagnosis,Side original,Side optimized,boolean equalResults,int groups,int measuredPairs,Double measuredSpeedup,String verdict){
        @JsonProperty public String counterSource(){return SOURCE;}
        @JsonProperty public String counterScope(){return "STATEMENT";}
        @JsonProperty public Map<String,Metric> metrics(){return METRICS;}
        @JsonProperty public int warmupPairs(){return 1;}
        @JsonProperty public String pairOrder(){return "ALTERNATING_OPTIMIZED_FIRST";}
    }
    static void printCounters(PrintWriter out,long rows,long times,int pairs,String reasons){
        out.printf("  有效样本：检查行数 %d/%d，服务端耗时 %d/%d%s%n",rows,pairs,times,pairs,
                rows==pairs && times==pairs?"":"；缺失原因："+reasons);
    }
    record ColumnShape(String label,int jdbcType,String typeName,int precision,int scale,boolean signed){}
    record Rows(Map<List<String>,Integer> bag,List<ColumnShape> columns,int count){}
    interface Reader{Rows read(ResultSet r)throws SQLException;}
    record Result(Rows rows,Run run){Map<List<String>,Integer> bag(){return rows.bag();}}
    static final class BudgetExceeded extends SQLException{}
    static Rows projectedRows(ResultSet r)throws SQLException{return projectedRows(r,false);}
    static Rows projectedRows(ResultSet r,boolean ordered)throws SQLException{
        var md=r.getMetaData();int cols=md.getColumnCount();if(cols<1||cols>8)throw new BudgetExceeded();
        var shape=new ArrayList<ColumnShape>();
        for(int i=1;i<=cols;i++)shape.add(new ColumnShape(md.getColumnLabel(i),md.getColumnType(i),md.getColumnTypeName(i),md.getPrecision(i),md.getScale(i),md.isSigned(i)));
        var bag=new HashMap<List<String>,Integer>();int rows=0,bytes=0;
        while(r.next()){
            if(++rows>10000)throw new BudgetExceeded();
            var values=new ArrayList<String>();
            for(int i=1;i<=cols;i++){
                byte[] v=r.getBytes(i);if(v!=null&&(v.length>256||(bytes+=v.length)>2097152))throw new BudgetExceeded();
                values.add(v==null?null:Base64.getEncoder().encodeToString(v));
            }
            // Hidden ordinal makes the same typed comparison sensitive to order, including duplicates.
            if(ordered)values.add(Integer.toString(rows));
            bag.merge(values,1,Integer::sum);
        }
        return new Rows(bag,shape,rows);
    }
    private static Rows groupedRows(ResultSet r)throws SQLException{
        var bag=new HashMap<List<String>,Integer>();int n=0;
        while(r.next()){
            if(++n>10000)throw new BudgetExceeded();
            byte[] key=r.getBytes(1);
            bag.merge(Arrays.asList(key==null?null:Base64.getEncoder().encodeToString(key),r.getString(2)),1,Integer::sum);
        }
        return new Rows(bag,List.of(),n);
    }
    private static final String HISTORY=" FROM "+SOURCE+" WHERE THREAD_ID=(SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID())";
    private static String unavailable(SQLException e)throws SQLException{
        TraditionalPlan.Capture.rethrowSessionFailure(e);
        return switch(e.getErrorCode()){
            case 1044,1142,1143 -> "COUNTERS_PERMISSION_DENIED";
            case 1054,1109,1146 -> "COUNTERS_UNAVAILABLE";
            default -> throw e;
        };
    }
    static Result run(Statement s,String sql)throws SQLException{
        return run(s,sql,GroupedYearComparison::groupedRows);
    }
    static Result run(Statement s,String sql,Reader reader)throws SQLException{
        // Text alone is not an execution identity: adjacent rounds can run the exact same SQL.
        Long watermark=null;String missing="COUNTERS_UNAVAILABLE";
        try(var r=s.executeQuery("SELECT COALESCE(MAX(EVENT_ID),0)"+HISTORY)){
            if(r.next() && r.getObject(1)!=null)watermark=r.getLong(1);
        }catch(SQLException e){missing=unavailable(e);}
        Rows bag;try(var r=s.executeQuery(sql)){bag=reader.read(r);}
        // Compatible with 8.0.20 as well as newer servers. Only the current session's most
        // recent statement is eligible; never search older history for a matching SQL string.
        if(watermark==null)return new Result(bag,new Run(null,null,missing));
        try(var r=s.executeQuery("SELECT SQL_TEXT, ROWS_EXAMINED, TIMER_WAIT, EVENT_ID"+HISTORY+" ORDER BY EVENT_ID DESC LIMIT 1")){
            if(!r.next() || !sql.equals(r.getString(1)) || r.getObject(4)==null || r.getLong(4)<=watermark)return new Result(bag,new Run(null,null,"UNATTRIBUTED_COUNTERS"));
            Long rows=r.getObject(2)==null?null:r.getLong(2);
            // TIMER_WAIT is unsigned. Out-of-range values cannot describe a bounded SELECT.
            // Do not let Connector/J's getLong conversion destroy a completed result comparison.
            Object timer=r.getObject(3);
            Double ms=timer==null || timer instanceof java.math.BigInteger n && n.bitLength()>63
                    ?null:r.getLong(3)/1_000_000_000.0;
            if(rows!=null && rows<0)rows=null;
            if(ms!=null && ms<=0)ms=null;
            return new Result(bag,new Run(rows,ms,rows==null||ms==null?"INCOMPLETE_COUNTERS":null));
        }catch(SQLException e){
            // Missing grant, table, column or disabled Performance Schema; not broken transport, cancellation or timeout.
            return new Result(bag,new Run(null,null,unavailable(e)));
        }
    }
    static double median(double[] x){Arrays.sort(x);return (x[(x.length-1)/2]+x[x.length/2])/2;}
    static Side side(String sql,String json,List<Run> measurements)throws IOException{
        var nodes=new MysqlAdvisor().parseExplain(json).tableAccesses().stream().map(n->Map.of(
            "path",n.path(),"table",n.table().orElse("?"),"access",n.accessType().orElse("?"),"key",n.chosenKey().orElse("无"),
            "estimatedRows",n.estimatedRows().map(Object::toString).orElse("?"))).toList();
        return new Side(sql,nodes,new ObjectMapper().readTree(json),measurements,
            measurements.stream().anyMatch(m->m.rowsExamined()==null)?null:median(measurements.stream().mapToDouble(Run::rowsExamined).toArray()),
            measurements.stream().anyMatch(m->m.serverMs()==null)?null:median(measurements.stream().mapToDouble(Run::serverMs).toArray()));
    }
    static Report compare(Connection c,String sql)throws Exception{
        return compare(c,sql,new MysqlAdvisor().prepareAnalysis(sql),x->{});
    }
    static final class Rejected extends Exception{
        final String code;
        final String detailCode;
        Rejected(String code,String detail){this(code,detail,null);}
        Rejected(String code,String detail,String detailCode){super(detail);this.code=code;this.detailCode=detailCode;}
    }
    static Report compare(Connection c,String sql,MysqlAdvisor.PreparedAnalysis prepared,
                          java.util.function.Consumer<MysqlAdvisor.PlannedAnalysis> diagnosed)throws Exception{
        return compare(c,sql,prepared,diagnosed,null);
    }
    static Report compare(Connection c,String sql,MysqlAdvisor.PreparedAnalysis prepared,
                          java.util.function.Consumer<MysqlAdvisor.PlannedAnalysis> diagnosed,
                          java.util.function.Consumer<com.fasterxml.jackson.databind.node.ObjectNode> profiling)throws Exception{
        String t=table(sql);
        try(var s=c.createStatement()){
            s.setQueryTimeout(6);
            s.execute("SET SESSION max_execution_time=5000");
            s.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            var evidence=prepared.inspect(c);diagnosed.accept(evidence);var report=evidence.report();
            var candidates=report.rewriteCandidates().stream().filter(k->k.ruleCode().equals("YEAR_EQ_TO_RANGE")).toList();
            if(candidates.size()!=1)throw new Rejected("NO_UNIQUE_CANDIDATE","没有唯一且满足元数据前提的年份改写。");
            try(var r=s.executeQuery("SELECT ENGINE FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='"+t+"'")){
                if(!r.next() || !"InnoDB".equals(r.getString(1)))throw new Rejected("ENGINE_NOT_CONFIRMED","未确认目标为 InnoDB 基础表。");
            }
            String candidate=candidates.getFirst().candidateSql();
            return measure(s,sql,candidate,evidence.originalPlanJson(),report,GroupedYearComparison::groupedRows,profiling);
        }finally{try(var end=c.createStatement()){end.execute("ROLLBACK");}}
    }
    static Report measure(Statement s,String sql,String candidate,String originalJson,AnalysisReport report,Reader reader,
                          java.util.function.Consumer<com.fasterxml.jackson.databind.node.ObjectNode> profiling)throws Exception{
            String[] queries={sql,candidate},plans=new String[2];
            plans[0]=originalJson;
            try(var r=s.executeQuery("EXPLAIN FORMAT=JSON "+candidate)){if(!r.next())throw new SQLException("Missing candidate plan");plans[1]=r.getString(1);}
            var ms=List.of(new ArrayList<Run>(),new ArrayList<Run>());
            boolean equal=true; int groups=0;
            s.execute("SET SESSION sql_select_limit=10001");
            for(int pair=0;pair<=8;pair++){
                int first=pair%2;
                Result a;
                if(pair==0 && profiling!=null){
                    var profiled=WorkloadProfiling.warmup(s,sql,()->run(s,sql,reader));
                    a=profiled.value();profiling.accept(profiled.observation());
                }else a=run(s,queries[first],reader);
                var b=run(s,queries[1-first],reader);
                groups=(first==0?a:b).rows().count(); equal &= a.rows().equals(b.rows());
                if(pair!=0){ms.get(first).add(a.run());ms.get(1-first).add(b.run());}
            }
            var a=side(sql,plans[0],ms.get(0));var b=side(candidate,plans[1],ms.get(1));
            boolean complete=a.medianRowsExamined()!=null && b.medianRowsExamined()!=null && a.medianServerMs()!=null && b.medianServerMs()!=null;
            String verdict=!equal?"结果不一致，不要采用改写。":!complete?"结果一致，但扫描行数或耗时不完整；不判定整体性能收益。":b.medianServerMs()<a.medianServerMs()?"结果一致，本次实测改写更快。":"结果一致，本次未测得提速。";
            if(!complete){
                var reasons=new LinkedHashSet<>(a.counters().reasons());
                reasons.addAll(b.counters().reasons());
                if(reasons.contains("COUNTERS_PERMISSION_DENIED"))verdict+=" 隔离账号无权读取语句历史或线程信息。";
                if(reasons.contains("COUNTERS_UNAVAILABLE"))verdict+=" 语句计数器不可用，请核对 Performance Schema 配置。";
                if(reasons.contains("UNATTRIBUTED_COUNTERS"))verdict+=" 无法将最近的历史事件归属到本轮 SQL。";
                if(reasons.contains("INCOMPLETE_COUNTERS"))verdict+=" 历史事件缺少有效的行数或计时。";
            }
            return new Report(report,a,b,equal,groups,8,equal && complete?a.medianServerMs()/b.medianServerMs():null,verdict);
    }

}
