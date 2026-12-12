package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class YearRangeRewriteIT {
    private static List<Integer> values(Connection c,String sql) throws SQLException {
        var rows=new ArrayList<Integer>();
        try(var s=c.createStatement();var rs=s.executeQuery(sql)){while(rs.next())rows.add(rs.getInt(1));}
        return rows;
    }
    private static List<List<String>> projection(Connection c,String sql) throws SQLException {
        var snapshot=new ArrayList<List<String>>();
        try(var st=c.createStatement();var rs=st.executeQuery(sql)){
            var md=rs.getMetaData();int width=md.getColumnCount();
            var labels=new ArrayList<String>();
            for(int i=1;i<=width;i++)labels.add(md.getColumnLabel(i));
            snapshot.add(labels);
            while(rs.next()){
                var row=new ArrayList<String>();
                for(int i=1;i<=width;i++)row.add(rs.getString(i));
                snapshot.add(row);
            }
        }
        return snapshot;
    }
    @Test void sameSnapshotAndIncompleteDateCounterexample() throws Exception {
        try(var mysql=MysqlTestFixture.container("mysql:8.0.44")){
            mysql.start();
            try(var c=mysql.createConnection("");var setup=c.createStatement()){
                setup.execute("CREATE TABLE dates(id INT PRIMARY KEY, d DATETIME(6), tag INT, INDEX(d))");
                setup.executeUpdate("INSERT INTO dates VALUES (1,NULL,0),(2,'2023-12-31 23:59:59.999999',0),"+
                    "(3,'2024-01-01',1),(4,'2024-02-29',2),(5,'2024-02-29',2),(6,'2024-12-31 23:59:59.999999',3),(7,'2025-01-01',0)");
                c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);
                String original="SELECT o.tag FROM dates o WHERE YEAR(o.d)=2024 ORDER BY o.id";
                var sdk=new MysqlAdvisor();
                var candidate=sdk.analyze(c,original,AnalyzeOptions.DEFAULT).rewriteCandidates().getFirst();
                assertEquals(List.of(1,2,2,3),values(c,original));
                assertEquals(values(c,original),values(c,candidate.candidateSql()));
                for(String sql:List.of(original,candidate.candidateSql()))
                    assertNotNull(sdk.parseExplain(sdk.explain(c,sql)).root());
                c.rollback();
                setup.execute("CREATE TABLE amounts(id INT PRIMARY KEY, amount INT NULL, INDEX(amount))");
                setup.executeUpdate("INSERT INTO amounts VALUES (1,NULL),(2,1),(3,2),(4,1),(5,9)");
                c.commit(); // Shared fixture rows must survive each comparison rollback.
                String disjunction="SELECT amount FROM amounts WHERE amount=1 OR amount=2 OR amount=1 ORDER BY id";
                var in=sdk.analyze(c,disjunction,AnalyzeOptions.DEFAULT).rewriteCandidates().getFirst();
                assertEquals("OR_EQ_TO_IN",in.ruleCode());
                assertEquals(List.of(1,2,1),values(c,disjunction));
                assertEquals(values(c,disjunction),values(c,in.candidateSql()));
                for(String sql:List.of(disjunction,in.candidateSql()))
                    assertNotNull(sdk.parseExplain(sdk.explain(c,sql)).root());
                c.rollback();
                // Reuse this 8.0.44 instance; invisible columns must not enter a star expansion.
                setup.execute("CREATE TABLE star_fixture(z INT, hidden INT INVISIBLE, a INT)");
                setup.executeUpdate("INSERT INTO star_fixture(z,hidden,a) VALUES(8,99,3)");
                c.commit(); // Shared fixture rows must survive each comparison rollback.
                String star="SELECT * FROM star_fixture";
                String expanded=sdk.expandSelectStar(c,star).candidateSql();
                for(String query:List.of(star,expanded)){
                    try(var rs=setup.executeQuery(query)){
                        var md=rs.getMetaData();assertEquals(2,md.getColumnCount());
                        assertEquals("z",md.getColumnLabel(1));assertEquals("a",md.getColumnLabel(2));
                        assertTrue(rs.next());assertEquals(8,rs.getInt(1));assertEquals(3,rs.getInt(2));assertFalse(rs.next());
                    }
                }
                c.rollback();
                for(String originalStar:List.of(
                        "SELECT a.*, d.* FROM dates d LEFT JOIN amounts a USING(id) ORDER BY d.id",
                        "SELECT *, a.* FROM dates d LEFT JOIN amounts a ON a.id=d.id ORDER BY d.id",
                        "SELECT y.*, x.* FROM star_fixture x NATURAL JOIN star_fixture y ORDER BY x.z")){
                    var rewrite=sdk.expandSelectStar(c,originalStar);
                    var expected=projection(c,originalStar);
                    assertTrue(expected.size()>1,originalStar);
                    assertEquals(expected,projection(c,rewrite.candidateSql()),originalStar);
                }
                c.rollback();
                String composeWithSchema="SELECT id FROM dates HAVING id=3 OR id=4 ORDER BY id";
                var schemaSequence=sdk.rewriteSelect(c,composeWithSchema,EnumSet.of(
                    SelectRewriteSequence.Rule.HAVING,SelectRewriteSequence.Rule.OR_TO_IN));
                assertTrue(schemaSequence.steps().stream().allMatch(step->step.candidate().isPresent()));
                assertEquals(List.of(3,4),values(c,composeWithSchema));
                assertEquals(projection(c,composeWithSchema),projection(c,schemaSequence.candidateSql().orElseThrow()));
                c.rollback();
                String combined="SELECT tag FROM dates WHERE 1=1 HAVING tag>0 ORDER BY id";
                var sequence=sdk.rewriteSelect(combined,EnumSet.of(SelectRewriteSequence.Rule.HAVING,
                    SelectRewriteSequence.Rule.ALWAYS_TRUE,SelectRewriteSequence.Rule.RM_PARENTHESIS));
                assertEquals(3,sequence.steps().stream().filter(step->step.candidate().isPresent()).count());
                var tags=values(c,combined);
                assertEquals(List.of(1,2,2,3),tags);
                assertEquals(tags,values(c,sequence.candidateSql().orElseThrow()));
                c.rollback();
                setup.execute("CREATE TABLE insert_target(k INT PRIMARY KEY, hidden INT DEFAULT 9 INVISIBLE, v INT)");
                for(String verb:List.of("INSERT","REPLACE")){
                    String write=verb+" INTO insert_target SELECT id, tag FROM dates WHERE id<=2 ORDER BY id";
                    var namedSource=sdk.nameInsertColumns(c,write);
                    for(String statement:List.of(write,namedSource.candidateSql())){
                        if(verb.equals("REPLACE"))setup.executeUpdate("INSERT INTO insert_target(k,v) VALUES(1,77)");
                        setup.executeUpdate(statement);
                        assertEquals(List.of(List.of("k","hidden","v"),List.of("1","9","0"),List.of("2","9","0")),
                                projection(c,"SELECT k,hidden,v FROM insert_target ORDER BY k"));
                        c.rollback();
                    }
                }
                String insert="INSERT INTO star_fixture VALUES(17,20)";
                String named=sdk.nameInsertColumns(c,insert).candidateSql();
                assertEquals("INSERT INTO star_fixture (`z`, `a`) VALUES(17,20)",named);
                for(String query:List.of(insert,named)){
                    assertEquals(1,setup.executeUpdate(query));
                    try(var rs=setup.executeQuery("SELECT z,hidden,a FROM star_fixture WHERE z=17")){
                        assertTrue(rs.next());assertEquals(17,rs.getInt(1));assertNull(rs.getObject(2));
                        assertEquals(20,rs.getInt(3));assertFalse(rs.next());
                    }
                    c.rollback();
                }
                String count="SELECT COUNT(id) AS n FROM dates";
                String starCount=sdk.rewriteCountStar(c,count).candidateSql();
                assertEquals("SELECT COUNT(*) AS n FROM dates",starCount);
                assertEquals(values(c,count),values(c,starCount));
                assertThrows(IllegalArgumentException.class,()->sdk.rewriteCountStar(c,"SELECT COUNT(d) AS n FROM dates"));
                String distinct="SELECT DISTINCT * FROM dates ORDER BY id";
                String without=sdk.removeDistinctStar(c,distinct).candidateSql();
                assertEquals(values(c,distinct),values(c,without));
                setup.execute("CREATE TABLE hidden_pk(k INT INVISIBLE PRIMARY KEY, payload INT)");
                setup.executeUpdate("INSERT INTO hidden_pk(k,payload) VALUES (1,8),(2,8)");
                assertEquals(List.of(8),values(c,"SELECT DISTINCT * FROM hidden_pk"));
                assertEquals(List.of(8,8),values(c,"SELECT * FROM hidden_pk"));
                assertThrows(IllegalArgumentException.class,()->sdk.removeDistinctStar(c,"SELECT DISTINCT * FROM hidden_pk"));
                String having="SELECT tag FROM dates WHERE id=2 OR id>3 HAVING tag=2 OR tag=3 ORDER BY tag";
                var pushed=sdk.pushHaving(having);
                assertEquals(List.of(2,2,3),values(c,having));
                assertEquals(values(c,having),values(c,pushed.candidateSql()));
                String membership="SELECT o.tag FROM dates o WHERE o.tag IN (SELECT i.id FROM dates i) ORDER BY o.tag";
                String joined=sdk.joinMembership(c,membership).candidateSql();
                assertEquals(List.of(1,2,2,3),values(c,membership));
                assertEquals(values(c,membership),values(c,joined));
                String nonUnique="SELECT o.id FROM dates o WHERE o.id IN (SELECT i.tag FROM dates i) ORDER BY o.id";
                assertEquals(List.of(1,2,3),values(c,nonUnique));
                assertEquals(values(c,nonUnique),values(c,sdk.joinMembership(c,nonUnique).candidateSql()));
                setup.execute("CREATE TABLE regions_fixture (seq INT PRIMARY KEY, code INT NULL, enabled INT, tier INT, UNIQUE KEY uq(code)) ENGINE=InnoDB");
                setup.executeUpdate("INSERT INTO regions_fixture VALUES (1,NULL,1,1),(2,NULL,1,2),(3,1,0,2),(4,2,0,0),(5,9,1,0)");
                String filteredIn="SELECT amount AS choice FROM amounts o WHERE (id=2 OR id>=4) AND amount IN "+
                        "(SELECT code FROM regions_fixture r WHERE enabled=1 OR tier=2) ORDER BY id";
                String filteredJoin=sdk.joinMembership(c,filteredIn).candidateSql();
                assertEquals(List.of(1,1,9),values(c,filteredIn));
                assertEquals(projection(c,filteredIn),projection(c,filteredJoin));
                // In contrast to the positive IN filter, DISTINCT cannot rely on a nullable UNIQUE key.
                setup.execute("CREATE TABLE secondary_fixture (hidden_id INT INVISIBLE PRIMARY KEY, k INT NOT NULL, n INT NOT NULL, UNIQUE KEY uq(k,n)) ENGINE=InnoDB");
                setup.executeUpdate("INSERT INTO secondary_fixture(hidden_id,k,n) VALUES (1,2,3),(2,2,4)");
                String distinctVisible="SELECT DISTINCT * FROM secondary_fixture ORDER BY k,n";
                assertEquals(projection(c,distinctVisible),projection(c,sdk.removeDistinctStar(c,distinctVisible).candidateSql()));
                setup.execute("CREATE TABLE nullable_fixture (hidden_id INT INVISIBLE PRIMARY KEY, k INT NULL, UNIQUE KEY uq(k)) ENGINE=InnoDB");
                setup.executeUpdate("INSERT INTO nullable_fixture(hidden_id,k) VALUES (1,NULL),(2,NULL)");
                assertEquals(2,projection(c,"SELECT DISTINCT * FROM nullable_fixture").size()); // header + one row
                assertEquals(3,projection(c,"SELECT * FROM nullable_fixture").size());
                assertThrows(IllegalArgumentException.class,()->sdk.removeDistinctStar(c,"SELECT DISTINCT * FROM nullable_fixture"));
                assertEquals("CLA.016",sdk.reviewUpdateKey(c,"UPDATE dates SET id=99 WHERE id=1").getFirst().code());
                String quotedUpdate="UPDATE `dates` AS a JOIN dates AS b ON a.id=b.id SET `b`.`id`=99 WHERE a.id=1";
                var quoted=sdk.prepareWorkloadMetadata(quotedUpdate).inspect(c).getFirst();
                assertEquals("CLA.016",quoted.code());assertEquals("`b`.`id`",quoted.evidence().getFirst().value());
                assertEquals(List.of(1),values(c,"SELECT id FROM dates WHERE id=1"));
                assertTrue(sdk.reviewUpdateKey(c,"UPDATE dates SET tag=id WHERE id=1").isEmpty());
                // Isolated fixture only; emulate legacy data with an incomplete month.
                setup.execute("SET SESSION sql_mode=''");
                setup.executeUpdate("INSERT INTO dates VALUES (8,'2024-00-00',4)");
                assertNotEquals(values(c,original),values(c,candidate.candidateSql()));
                c.rollback();
            }
        }
    }
}
