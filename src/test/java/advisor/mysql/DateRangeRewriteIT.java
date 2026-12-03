package advisor.mysql;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Executed by VerifyReleaseIT.packagedCommands for each pinned version, on its existing container. */
final class DateRangeRewriteIT {
    private static final String INDEXED="day_indexed", SCAN="day_scan", INVALID="day_invalid";
    private static final String ROWS="(1,NULL,11),(2,'2024-02-28 23:59:59.999999',12),"+
            "(3,'2024-02-29 00:00:00',7),(4,'2024-02-29 08:15:00',NULL),"+
            "(5,'2024-02-29 10:00:00',7),(6,'2024-02-29 23:59:59.999999',9),(7,'2024-03-01 00:00:00',13)";
    private static final ObjectMapper JSON=new ObjectMapper();
    private static String sql(String table){return "SELECT tag FROM "+table+" WHERE DATE(dt)='2024-02-29'";}
    static void prepare(Connection admin)throws SQLException{
        try(var s=admin.createStatement()){
            for(String table:List.of(INDEXED,SCAN)){
                s.execute("CREATE TABLE "+table+"(id INT PRIMARY KEY,dt DATETIME(6),tag INT"+
                        (table.equals(INDEXED)?",KEY ix_dt(dt)":"")+") ENGINE=InnoDB");
                s.executeUpdate("INSERT INTO "+table+" VALUES "+ROWS);
            }
            s.execute("CREATE TABLE "+INVALID+" LIKE "+SCAN);
            s.execute("SET @saved_day_mode=@@SESSION.sql_mode");
            try{
                s.execute("SET SESSION sql_mode=''");
                s.executeUpdate("INSERT INTO "+INVALID+" VALUES (1,'2024-03-00',4)");
            }finally{s.execute("SET SESSION sql_mode=@saved_day_mode");}
            s.execute("CREATE TEMPORARY TABLE "+INDEXED+"(dt VARCHAR(32),tag INT)");
            try{
                var shadowed=new MysqlAdvisor().analyze(admin,sql(INDEXED),AnalyzeOptions.DEFAULT);
                assertTrue(shadowed.findings().stream().anyMatch(f->f.code().equals("NON_SARGABLE_PREDICATE")));
                assertTrue(shadowed.rewriteCandidates().isEmpty());
                assertTrue(shadowed.warnings().stream().anyMatch(w->w.contains(INDEXED)));
            }finally{s.execute("DROP TEMPORARY TABLE "+INDEXED);}
        }
    }
    static void compare(VerificationConnectionFactory reader,Path evidenceDir)throws Exception{
        var sdk=new MysqlAdvisor();
        var summary=JSON.createObjectNode();
        summary.put("fixture","synthetic").put("transaction","REPEATABLE READ / CONSISTENT SNAPSHOT / READ ONLY")
                .put("timing","未实测");
        var checks=summary.putArray("validDateCases");
        try(var c=reader.open()){
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try(var s=c.createStatement()){
                s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
                var expected=Arrays.asList(7,null,7,9);
                for(String table:List.of(INDEXED,SCAN)){
                    for(boolean ordered:List.of(false,true)){
                        String original=sql(table)+(ordered?" ORDER BY id":"");
                        var report=sdk.analyze(c,original,AnalyzeOptions.DEFAULT);
                        var rewrite=day(report);
                        var before=values(c,original);
                        var after=values(c,rewrite.candidateSql());
                        if(ordered){assertEquals(expected,before);assertEquals(before,after);}
                        else{assertEquals(bag(expected),bag(before));assertEquals(bag(before),bag(after));}
                        var check=checks.addObject().put("table",table).put("comparison",ordered?"sequence":"multiset");
                        check.set("originalTags",JSON.valueToTree(before));check.set("candidateTags",JSON.valueToTree(after));
                        if(!ordered)savePlans(sdk,c,evidenceDir,table,original,rewrite);
                    }
                }
                // Not a valid-input equivalence failure: March day zero sorts BETWEEN
                // Feb 29 and March 1, but its extracted DATE is not Feb 29.
                String original=sql(INVALID);
                var rewrite=day(sdk.analyze(c,original,AnalyzeOptions.DEFAULT));
                assertTrue(rewrite.preconditions().stream().anyMatch(t->t.contains("零日")));
                var before=values(c,original);var after=values(c,rewrite.candidateSql());
                assertEquals(List.of(),before);assertEquals(List.of(4),after);
                var counterexample=summary.putObject("invalidDateCounterexample").put("input","2024-03-00");
                counterexample.set("originalTags",JSON.valueToTree(before));counterexample.set("candidateTags",JSON.valueToTree(after));
            }finally{c.rollback();}
        }
        Files.writeString(evidenceDir.resolve("day-results.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
    }
    private static RewriteCandidate day(AnalysisReport report){
        var matches=report.rewriteCandidates().stream().filter(r->r.ruleCode().equals("DATE_EQ_TO_RANGE")).toList();
        assertEquals(1,matches.size());assertEquals("PENDING_VALIDATION",matches.getFirst().status());return matches.getFirst();
    }
    private static List<Integer> values(Connection c,String sql)throws SQLException{
        var values=new ArrayList<Integer>();
        try(var s=c.createStatement();var r=s.executeQuery(sql)){
            while(r.next())values.add(r.getObject(1,Integer.class));
        }return values;
    }
    private static Map<Integer,Integer> bag(List<Integer> rows){
        var counts=new HashMap<Integer,Integer>();
        for(var row:rows)counts.merge(row,1,Integer::sum);
        return counts;
    }
    private static void savePlans(MysqlAdvisor sdk,Connection c,Path dir,String table,String sql,RewriteCandidate rewrite)throws Exception{
        String before=sdk.explain(c,sql),after=sdk.explain(c,rewrite.candidateSql());
        var comparison=sdk.comparePlans(before,after);
        assertFalse(comparison.original().isEmpty());assertFalse(comparison.candidate().isEmpty());
        var out=JSON.createObjectNode();
        out.put("originalSql",sql).put("candidateSql",rewrite.candidateSql()).put("timing","未实测");
        out.set("originalPlan",JSON.readTree(before));out.set("candidatePlan",JSON.readTree(after));
        var compared=out.putObject("comparison");
        compared.put("mode",comparison.mode().name()).put("reason",comparison.reason());
        compared.set("original",JSON.valueToTree(comparison.original()));compared.set("candidate",JSON.valueToTree(comparison.candidate()));
        var fields=compared.putArray("fields");
        for(var field:comparison.fields()){
            var node=fields.addObject().put("metric",field.metric());
            node.set("original",JSON.valueToTree(field.original().orElse(null)));
            node.set("candidate",JSON.valueToTree(field.candidate().orElse(null)));
        }
        Files.writeString(dir.resolve(table+"-comparison.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(out));
    }
}
