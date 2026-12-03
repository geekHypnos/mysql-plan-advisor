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
    record Run(long rowsExamined,double serverMs){}
    record Side(String sql,Object accessPlan,Object fullPlan,List<Run> measured,double medianRowsExamined,double medianServerMs){}
    record Report(AnalysisReport diagnosis,Side original,Side optimized,boolean equalResults,int groups,int measuredPairs,double measuredSpeedup,String verdict){}
    record Result(Map<List<String>,Integer> bag,Run run){}
    static Result run(Statement s,String sql)throws SQLException{
        Map<List<String>,Integer> bag=new HashMap<>(); int n=0;
        try(var r=s.executeQuery(sql)){
            while(r.next()){
                if(++n>10000)throw new SQLException("Too many groups");
                byte[] key=r.getBytes(1);
                bag.merge(Arrays.asList(key==null?null:Base64.getEncoder().encodeToString(key),r.getString(2)),1,Integer::sum);
            }
        }
        try(var r=s.executeQuery("SELECT SQL_TEXT, ROWS_EXAMINED, TIMER_WAIT FROM performance_schema.events_statements_history WHERE THREAD_ID=PS_CURRENT_THREAD_ID() ORDER BY EVENT_ID DESC LIMIT 1")){
            if(!r.next() || !sql.equals(r.getString(1)) || r.getObject(2)==null || r.getObject(3)==null || r.getLong(3)<=0)
                throw new SQLException("Missing attributable statement counters");
            return new Result(bag,new Run(r.getLong(2),r.getLong(3)/1_000_000_000.0));
        }
    }
    static double median(double[] x){Arrays.sort(x);return (x[(x.length-1)/2]+x[x.length/2])/2;}
    static Side side(String sql,String json,List<Run> measurements)throws IOException{
        var nodes=new MysqlAdvisor().parseExplain(json).tableAccesses().stream().map(n->Map.of(
            "table",n.table().orElse("?"),"access",n.accessType().orElse("?"),"key",n.chosenKey().orElse("无"),
            "estimatedRows",n.estimatedRows().map(Object::toString).orElse("?"))).toList();
        return new Side(sql,nodes,new ObjectMapper().readTree(json),measurements,
            median(measurements.stream().mapToDouble(Run::rowsExamined).toArray()),median(measurements.stream().mapToDouble(Run::serverMs).toArray()));
    }
    static Report compare(Connection c,String sql)throws Exception{
        String t=table(sql);
        try(var s=c.createStatement()){
            s.setQueryTimeout(6);
            s.execute("SET SESSION max_execution_time=5000");
            s.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            var report=new MysqlAdvisor().analyze(c,sql,AnalyzeOptions.DEFAULT);
            var candidates=report.rewriteCandidates().stream().filter(k->k.ruleCode().equals("YEAR_EQ_TO_RANGE")).toList();
            if(candidates.size()!=1)throw new IllegalArgumentException("No proven YEAR range candidate");
            try(var r=s.executeQuery("SELECT ENGINE FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='"+t+"'")){
                if(!r.next() || !"InnoDB".equals(r.getString(1)))throw new SQLException("Requires InnoDB");
            }
            String candidate=candidates.getFirst().candidateSql();
            String[] queries={sql,candidate},plans=new String[2];
            for(int i=0;i<2;i++)try(var r=s.executeQuery("EXPLAIN FORMAT=JSON "+queries[i])){r.next();plans[i]=r.getString(1);}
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
            String verdict=!equal?"结果不一致，不要采用改写。":b.medianServerMs()<a.medianServerMs()?"结果一致，本次实测改写更快。":"结果一致，本次未测得提速。";
            return new Report(report,a,b,equal,groups,8,a.medianServerMs()/b.medianServerMs(),verdict);
        }finally{try(var end=c.createStatement()){end.execute("ROLLBACK");}}
    }
}
