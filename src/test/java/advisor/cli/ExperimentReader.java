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
        WorkloadOnline.target(c,new WorkloadTarget(url,"reader","fixture",Map.of()));
        try(var s=c.createStatement()){
            s.setQueryTimeout(6);
            s.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
            try{
                var sides=new ArrayList<ObjectNode>();
                var measurements=new ArrayList<List<Run>>();
                for(var sql:queries){
                    var side=report.putObject(sides.isEmpty()?"original":"rewrite");
                    try(var r=s.executeQuery("EXPLAIN FORMAT=JSON "+sql)){
                        assertTrue(r.next());side.set("plan",WorkloadOnline.accesses(r.getString(1)));
                    }
                    assertFalse(side.path("plan").isEmpty());
                    sides.add(side);measurements.add(new ArrayList<>());
                }
                Rows expected=null;
                for(int round=0;round<=8;round++){
                    for(int j=0;j<queries.size();j++){
                        int i=(round+j)%queries.size();
                        var observation=run(s,queries.get(i),GroupedYearComparison::projectedRows);
                        assertNull(s.getWarnings());
                        if(expected==null)expected=observation.rows();
                        assertTrue(expected.equals(observation.rows()),"typed result mismatch");
                        if(round>0){
                            assertNull(observation.run().reasonCode());
                            measurements.get(i).add(observation.run());
                        }
                    }
                }
                for(int i=0;i<sides.size();i++){
                    var side=sides.get(i);
                    var rounds=measurements.get(i);
                    side.set("rounds",WorkloadOnline.JSON.valueToTree(rounds));
                    side.put("rowsExaminedMedian",median(rounds.stream().mapToDouble(Run::rowsExamined).toArray()))
                            .put("serverMsMedian",median(rounds.stream().mapToDouble(Run::serverMs).toArray()))
                            .put("resultRows",expected.count());
                }
                return expected;
            }finally{s.execute("ROLLBACK");}
        }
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
