package advisor.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import advisor.core.*;
import static advisor.cli.GroupedYearComparison.*;
import static org.junit.jupiter.api.Assertions.*;

/** Test classpath only. Read-only side has no administrator handle. */
public final class ExperimentReader {
    public static Object measure(Connection c,String url,List<String> queries,ObjectNode report)throws Exception{
        return measure(c,url,()->queries,report,null);
    }
    public interface Approved {List<String> queries()throws Exception;}
    public static Object measure(Connection c,String url,Approved approved,ObjectNode report,
            java.util.function.BiFunction<String,String,String> binding)throws Exception{
        boolean lab=binding!=null;
        WorkloadOnline.target(c,new WorkloadTarget(url,"reader","fixture",Map.of()));
        try(var s=c.createStatement()){
            s.setQueryTimeout(lab?5:6);
            if(lab){
                s.execute("SET SESSION max_execution_time=5000");
                s.execute("SET SESSION sql_select_limit=10001");
            }
            s.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            try{
                var queries=approved.queries();
                var sides=new ArrayList<ObjectNode>();
                var measurements=new ArrayList<List<Run>>();
                for(var sql:queries){
                    var side=report.putObject(sides.isEmpty()?"original":"rewrite");
                    try(var r=s.executeQuery("EXPLAIN FORMAT=JSON "+sql)){
                        assertTrue(r.next());
                        String json=r.getString(1);
                        side.set("plan",WorkloadOnline.accesses(json));
                        if(lab)bindPlan(side,json,binding);
                    }
                    assertFalse(side.path("plan").isEmpty());
                    sides.add(side);measurements.add(new ArrayList<>());
                }
                Rows expected=null;
                for(int round=0;round<=8;round++){
                    var order=lab?report.withArray("order").addArray():null;
                    for(int j=0;j<queries.size();j++){
                        int i=(round+j)%queries.size();
                        if(lab)order.add(i);
                        var observation=run(s,queries.get(i),r->{
                            var rows=projectedRows(r);
                            if(r.getWarnings()!=null||s.getWarnings()!=null)throw new SQLWarning("RESULT_WARNING");
                            return rows;
                        });
                        assertNull(s.getWarnings());
                        if(expected==null)expected=observation.rows();
                        if(!expected.equals(observation.rows())){
                            if(!lab)fail("typed result mismatch");
                            report.put("resultMismatch",true);
                        }
                        if(round>0){
                            if(!lab)assertNull(observation.run().reasonCode());
                            measurements.get(i).add(observation.run());
                        }
                    }
                }
                String resultHash=null;
                if(lab){
                    var hash=java.security.MessageDigest.getInstance("SHA-256");
                    hash.update(WorkloadOnline.JSON.writeValueAsBytes(expected.columns()));
                    var rows=new TreeMap<String,Integer>();
                    for(var entry:expected.bag().entrySet())rows.put(WorkloadOnline.JSON.writeValueAsString(entry.getKey()),entry.getValue());
                    resultHash=HexFormat.of().formatHex(hash.digest(WorkloadOnline.JSON.writeValueAsBytes(rows)));
                }
                for(int i=0;i<sides.size();i++){
                    var side=sides.get(i);
                    var rounds=measurements.get(i);
                    side.set("rounds",WorkloadOnline.JSON.valueToTree(rounds));
                    if(lab){
                        side.put("resultRows",expected.count()).put("resultSha256",resultHash);
                        String missing=IndexMatrix.summarize(side);
                        if(missing!=null)side.put("reasonCode",missing);
                        continue;
                    }
                    side.put("rowsExaminedMedian",median(rounds.stream().mapToDouble(Run::rowsExamined).toArray()))
                            .put("serverMsMedian",median(rounds.stream().mapToDouble(Run::serverMs).toArray()))
                            .put("resultRows",expected.count());
                }
                return expected;
            }finally{s.execute("ROLLBACK");}
        }
    }

    static void bindPlan(ObjectNode side,String json,java.util.function.BiFunction<String,String,String> binding){
        boolean used=false,unknown=false;
        int pos=0;
        for(var node:new MysqlAdvisor().parseExplain(json).tableAccesses()){
            var row=(ObjectNode)side.path("plan").get(pos++);
            String alias=node.table().orElse("");
            row.put("alias",alias).put("schema","fixture").put("queryBlock",0);
            if(alias.isEmpty()||alias.startsWith("<")){unknown=true;continue;}
            String key=binding.apply(alias,node.chosenKey().orElse(null));
            if(key!=null){
                used=true;
                row.put("selectedDefinition",key).put("physicalTable",key.split("[.]")[0]);
            }
        }
        if(unknown&&!used)side.putNull("selectedNewKey");else side.put("selectedNewKey",used);
    }
    public static void expectedResult(int id,Object result){
        Rows rows=(Rows)result;
        if(id==0){
            assertEquals(50,rows.count());
            for(int i=0;i<50;i++)assertEquals(1,rows.bag().get(List.of(encode(1+i*1000))));
        }
        if(id==214){
            assertEquals(1,rows.count());
            assertEquals(1,rows.bag().get(List.of(encode(99999),encode(9),encode(1),encode(99))));
        }
    }
    private static String encode(int n){
        return Base64.getEncoder().encodeToString(Integer.toString(n).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    /** Only this test can substitute a faulty query. Never expose it to CLI arguments. */
    public static void controls(String url,ObjectNode report)throws Exception{
        try(var c=DriverManager.getConnection(url,"reader","fixture-pass");var s=c.createStatement()){
            WorkloadOnline.target(c,new WorkloadTarget(url,"reader","fixture",Map.of()));
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            try{
                String all="SELECT label FROM orders WHERE state=1 OR state=2";
                String missing="SELECT label FROM orders WHERE state=1";
                var trials=AutomaticTrials.run(1,i->run(s,i==0?all:missing,GroupedYearComparison::projectedRows));
                var item=report.putObject("wrong");
                var opt=item.putObject("optimization");opt.putObject("baseline");
                opt.putArray("candidates").addObject().put("id","TEST_ONLY");
                AutomaticReport.measured(item,trials);
                assertEquals("RESULT_MISMATCH",item.at("/optimization/decision/status").asText());
                assertEquals(1,trials.order().size());
                for(boolean ordered:List.of(false,true)){
                    var order=AutomaticTrials.run(1,i->run(s,"SELECT id FROM orders WHERE id<=4 ORDER BY id "+(i==0?"ASC":"DESC"),
                            r->projectedRows(r,ordered)));
                    assertEquals(ordered,order.failures().containsValue("RESULT_MISMATCH"));
                }
                report.put("orderOnlyDifferenceDetected",true);
            }finally{s.execute("ROLLBACK");}
        }
        // Isolated test-only delay: the production admission gate does not permit SLEEP.
        var started=new CountDownLatch(1);
        var c=DriverManager.getConnection(url,"reader","fixture-pass");
        try{
            assertThrows(SQLTimeoutException.class,()->WorkloadDeadline.run(System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(500),
                    ()->c,owned->{
                        try(var s=owned.createStatement()){
                            started.countDown();
                            s.executeQuery("SELECT SLEEP(4)");
                        }
                        return 1;
                    }));
            assertEquals(0,started.getCount());
            report.put("timeout","TIMEOUT");
        }finally{c.close();}
    }
}
