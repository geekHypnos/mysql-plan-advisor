package advisor.mysql;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

/** Compare natural access paths in a separate schema of the disposable virtual DB only. */
final class IndexDifferenceEffects {
    private static final Pattern KEY = Pattern.compile("`sakila`\\.`(tickets|peers|covered)` `(idx_[abc](?:_[abc])*)` (\\(`[abc]`(?:,`[abc]`)*\\))");

    static void measure(Connection db, Map<Integer,String> queries, ObjectNode report) throws Exception {
        try (var s = db.createStatement()) {
            s.execute("CREATE DATABASE index_effects");
            s.execute("USE index_effects");
            s.execute("CREATE TABLE seed(id INT PRIMARY KEY,a INT,b INT,c INT,label VARCHAR(24)) ENGINE=InnoDB");
            s.execute("INSERT INTO seed WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<1000) "
                    + "SELECT n,IF(n%37=0,NULL,n%251),n%113,n%53,'fixture' FROM seq");
            var effects = report.putArray("indexEffects");
            for (var row : report.required("cases")) {
                int id = row.required("ordinal").asInt();
                if (id != 148 && !"MISMATCH".equals(row.at("/comparison/status").asText())) continue;
                String sql = queries.get(id);
                assertTrue(sql.startsWith("SELECT "));
                assertEquals(sql,row.required("sql").asText());
                var fixed = new TreeSet<String>();
                var physical = new TreeSet<String>();
                for (var ddl : row.required("upstreamIndexCases"))
                    fixed.addAll(RecursiveIndexComparison.keys(ddl.asText()));
                for (var table : row.required("catalogTables"))
                    for (var action : table.required("actions"))
                        physical.addAll(RecursiveIndexComparison.keys(action.required("ddlPreview").asText()));
                if (id == 148) assertEquals(fixed,physical);
                else assertNotEquals(fixed,physical);
                var entry = effects.addObject().put("ordinal",id);
                var baseline = run(s,sql,Set.of(),entry.putObject("baseline"));
                assertEquals(baseline,run(s,sql,fixed,entry.putObject("fixed")),sql);
                assertEquals(baseline,run(s,sql,physical,entry.putObject("physical")),sql);
                if (id == 148) {
                    // One new y row matches two x rows with the same join value.
                    s.execute("INSERT INTO seed VALUES (1001,2001,0,1,NULL),(1002,2001,0,1,NULL),(1003,2,2001,0,NULL)");
                    var control = entry.putObject("matchingRows");
                    var rows = run(s,sql,Set.of(),control.putObject("baseline"));
                    assertTrue(rows.containsAll(List.of(1001,1002)));
                    assertEquals(rows,run(s,sql,fixed,control.putObject("fixed")),sql);
                    assertEquals(rows,run(s,sql,physical,control.putObject("physical")),sql);
                    s.execute("DELETE FROM seed WHERE id>1000");
                }
            }
            assertEquals(26,effects.size()); // 25 frozen controls plus the correlated inner lookup (116)
        }
    }

    private static List<Integer> run(Statement s,String sql,Set<String> keys,ObjectNode output) throws Exception {
        for (String table : List.of("tickets","peers","covered")) {
            s.execute("CREATE TABLE "+table+" LIKE seed");
            s.execute("INSERT INTO "+table+" SELECT * FROM seed");
        }
        s.execute("CREATE INDEX idx_ab ON covered(a,b)");
        var indexes = output.putArray("indexes");
        for (String key : keys) {
            var m = KEY.matcher(key);
            assertTrue(m.matches(),key);
            s.execute("CREATE INDEX "+m.group(2)+" ON "+m.group(1)+m.group(3));
            indexes.add(key);
        }
        s.execute("ANALYZE TABLE tickets,peers,covered");
        var plan = output.putArray("plan");
        try (var r = s.executeQuery("EXPLAIN "+sql)) {
            while (r.next()) plan.addObject().put("block",r.getInt("id")).put("table",r.getString("table"))
                    .put("access",r.getString("type")).put("key",r.getString("key"));
        }
        assertFalse(plan.isEmpty());
        var ids = new ArrayList<Integer>();
        try (var r = s.executeQuery(sql)) {
            assertEquals(1,r.getMetaData().getColumnCount());
            while (r.next()) ids.add(r.getObject(1,Integer.class));
        }
        try (var r = s.executeQuery("SELECT SQL_TEXT,ROWS_EXAMINED,TIMER_WAIT FROM performance_schema.events_statements_history "
                +"WHERE THREAD_ID=(SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID()) "
                +"ORDER BY EVENT_ID DESC LIMIT 1")) {
            assertTrue(r.next());
            assertEquals(sql,r.getString(1));
            output.put("rowsExamined",r.getLong(2)).put("serverMs",r.getLong(3)/1e9);
            assertTrue(output.get("serverMs").asDouble()>0);
        }
        ids.sort(Comparator.nullsFirst(Integer::compareTo));
        output.put("resultRows",ids.size()).put("multisetSha256",RecursiveCommonIndexIT.sha(
                ids.toString().getBytes(StandardCharsets.UTF_8)));
        s.execute("DROP TABLE tickets,peers,covered");
        return ids;
    }
}
