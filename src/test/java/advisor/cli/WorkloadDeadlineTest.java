package advisor.cli;
import java.sql.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
class WorkloadDeadlineTest {
    @Test void abortDoesNotWaitForCancelAndNoLaterQueries() throws Exception{
        var cancel=new CountDownLatch(1);var abort=new CountDownLatch(1);var release=new CountDownLatch(1);
        var done=new CountDownLatch(1);var requests=new AtomicInteger();var opens=new AtomicInteger();
        Statement stmt=WorkloadCompareTest.proxy(Statement.class,(o,m,a)->switch(m.getName()){
            case "execute" -> {requests.incrementAndGet();release.await();yield true;}
            case "cancel" -> {cancel.countDown();release.await();yield null;}
            case "close" -> null;
            default -> throw new AssertionError(m);
        });
        Connection c=WorkloadCompareTest.proxy(Connection.class,(o,m,a)->switch(m.getName()){
            case "createStatement" -> stmt;
            case "abort" -> {abort.countDown();yield null;}
            case "close" -> null;
            default -> throw new AssertionError(m);
        });
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(250);
        try{
            assertThrows(SQLTimeoutException.class,()->WorkloadDeadline.run(end,()->{opens.incrementAndGet();return c;},conn->{
                try(var s=conn.createStatement()){s.execute("first");s.execute("forbidden-late");return true;}
                finally{done.countDown();}
            }));
            assertTrue(cancel.await(2,TimeUnit.SECONDS));assertTrue(abort.await(2,TimeUnit.SECONDS));
            assertThrows(SQLTimeoutException.class,()->WorkloadDeadline.run(end,()->{opens.incrementAndGet();return c;},conn->1));
        }finally{release.countDown();}
        assertTrue(done.await(2,TimeUnit.SECONDS));assertEquals(1,requests.get());assertEquals(1,opens.get());
    }
    @Test void expiredBatchKeepsEverySelectedEntryAndItsOfflineDiagnosis(){
        var templates=new java.util.ArrayList<advisor.workload.PtDigestReader.Template>();
        for(String id:java.util.List.of("A","B","C"))templates.add(new advisor.workload.PtDigestReader.Template(
                id,"update tasks set flag=?",1,java.math.BigDecimal.ONE,"UPDATE tasks SET flag=1",null,null));
        var ranked=advisor.workload.WorkloadRanking.top(new advisor.workload.PtDigestReader.Digest(templates,null),2);
        com.fasterxml.jackson.databind.node.ObjectNode report=WorkloadOnline.JSON.valueToTree(new advisor.workload.WorkloadAnalyzer().offline(ranked));
        var profile=new WorkloadTarget("jdbc:mysql://localhost/clone","reader","source",java.util.Map.of());
        int exit=WorkloadOnline.run(report,ranked,profile,()->{throw new AssertionError("late open");},true,false,System.nanoTime()-1);
        assertEquals(1,exit);assertEquals(2,report.path("items").size());
        for(int i=0;i<2;i++){
            var item=report.path("items").get(i);
            assertEquals(i==0?"A":"B",item.path("checksum").asText());
            assertEquals("BATCH_BUDGET_EXHAUSTED",item.at("/verification/reasonCode").asText());
            assertEquals("NOT_ATTEMPTED",item.at("/rewrite/status").asText());
            assertTrue(item.path("findings").toString().contains("CLA.015"));
        }
    }
    @Test void lateOpenIsDiscardedWithoutExecuting() throws Exception{
        var release=new CountDownLatch(1);var closed=new CountDownLatch(1);
        var c=WorkloadCompareTest.proxy(Connection.class,(o,m,a)->{if(m.getName().equals("close"))closed.countDown();return null;});
        try{
            assertThrows(SQLTimeoutException.class,()->WorkloadDeadline.run(System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(250),
                ()->{try{release.await();}catch(InterruptedException e){throw new SQLException(e);}return c;},
                conn->{throw new AssertionError("late analysis");}));
        }finally{release.countDown();}
        assertTrue(closed.await(2,TimeUnit.SECONDS));
    }
}
