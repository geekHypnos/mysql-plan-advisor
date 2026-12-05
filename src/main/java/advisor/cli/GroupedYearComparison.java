package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    record Side(String sql,Object accessPlan,Object fullPlan,List<Run> measured,Double medianRowsExamined,Double medianServerMs){}
    record Report(AnalysisReport diagnosis,Side original,Side optimized,boolean equalResults,int groups,int measuredPairs,Double measuredSpeedup,String verdict){}
    record Result(Map<List<String>,Integer> bag,Run run){}
    private static final String HISTORY=" FROM performance_schema.events_statements_history WHERE THREAD_ID=(SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID())";
    private static boolean unavailable(SQLException e){return Set.of(1044,1054,1109,1142,1146).contains(e.getErrorCode());}
    static Result run(Statement s,String sql)throws SQLException{
        // Text alone is not an execution identity: adjacent rounds can run the exact same SQL.
        Long watermark=null;
        try(var r=s.executeQuery("SELECT COALESCE(MAX(EVENT_ID),0)"+HISTORY)){
            if(r.next() && r.getObject(1)!=null)watermark=r.getLong(1);
        }catch(SQLException e){if(!unavailable(e))throw e;}
        Map<List<String>,Integer> bag=new HashMap<>(); int n=0;
        try(var r=s.executeQuery(sql)){
            while(r.next()){
                if(++n>10000)throw new SQLException("Too many groups");
                byte[] key=r.getBytes(1);
                bag.merge(Arrays.asList(key==null?null:Base64.getEncoder().encodeToString(key),r.getString(2)),1,Integer::sum);
            }
        }
        // Compatible with 8.0.20 as well as newer servers. Only the current session's most
        // recent statement is eligible; never search older history for a matching SQL string.
        if(watermark==null)return new Result(bag,new Run(null,null,"COUNTERS_UNAVAILABLE"));
        try(var r=s.executeQuery("SELECT SQL_TEXT, ROWS_EXAMINED, TIMER_WAIT, EVENT_ID"+HISTORY+" ORDER BY EVENT_ID DESC LIMIT 1")){
            if(!r.next() || !sql.equals(r.getString(1)) || r.getObject(4)==null || r.getLong(4)<=watermark)return new Result(bag,new Run(null,null,"UNATTRIBUTED_COUNTERS"));
            Long rows=r.getObject(2)==null?null:r.getLong(2);
            Double ms=r.getObject(3)==null?null:r.getLong(3)/1_000_000_000.0;
            if(rows!=null && rows<0)rows=null;
            if(ms!=null && ms<=0)ms=null;
            return new Result(bag,new Run(rows,ms,rows==null||ms==null?"INCOMPLETE_COUNTERS":null));
        }catch(SQLException e){
            // Missing grant, table, column or disabled Performance Schema; not broken transport, cancellation or timeout.
            if(!unavailable(e))throw e;
            return new Result(bag,new Run(null,null,"COUNTERS_UNAVAILABLE"));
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
        Rejected(String code,String detail){super(detail);this.code=code;}
    }
    static Report compare(Connection c,String sql,MysqlAdvisor.PreparedAnalysis prepared,
                          java.util.function.Consumer<MysqlAdvisor.PlannedAnalysis> diagnosed)throws Exception{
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
            String[] queries={sql,candidate},plans=new String[2];
            plans[0]=evidence.originalPlanJson();
            try(var r=s.executeQuery("EXPLAIN FORMAT=JSON "+candidate)){if(!r.next())throw new SQLException("Missing candidate plan");plans[1]=r.getString(1);}
            var ms=List.of(new ArrayList<Run>(),new ArrayList<Run>());
            boolean equal=true; int groups=0;
            s.execute("SET SESSION sql_select_limit=10001");
            for(int pair=0;pair<=8;pair++){
                int first=pair%2;
                var a=run(s,queries[first]);var b=run(s,queries[1-first]);
                groups=(first==0?a:b).bag().size(); equal &= a.bag().equals(b.bag());
                if(pair!=0){ms.get(first).add(a.run());ms.get(1-first).add(b.run());}
            }
            var a=side(sql,plans[0],ms.get(0));var b=side(candidate,plans[1],ms.get(1));
            boolean complete=a.medianRowsExamined()!=null && b.medianRowsExamined()!=null && a.medianServerMs()!=null && b.medianServerMs()!=null;
            String verdict=!equal?"结果不一致，不要采用改写。":!complete?"结果一致，但扫描行数或耗时不完整；不判定整体性能收益。":b.medianServerMs()<a.medianServerMs()?"结果一致，本次实测改写更快。":"结果一致，本次未测得提速。";
            return new Report(report,a,b,equal,groups,8,equal && complete?a.medianServerMs()/b.medianServerMs():null,verdict);
        }finally{try(var end=c.createStatement()){end.execute("ROLLBACK");}}
    }
}
