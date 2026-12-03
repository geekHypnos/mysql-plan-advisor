package advisor.mysql;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fixed upstream statements, local synthetic DDL/data. No production workload or additional container. */
final class SoarRewriteFixtureIT {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String DB="soarrewritefixture";
    static void prepare(Statement st)throws SQLException{
        st.execute("CREATE DATABASE "+DB);
        String prefix=DB+".";
        st.execute("CREATE TABLE "+prefix+"Drivers(state VARCHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin,col INT,col1 INT) ENGINE=InnoDB");
        st.execute("INSERT INTO "+prefix+"Drivers VALUES ('GA',1,0),('GA',0,2),('TX',0,2),('ga',0,0),('GA ',0,0),(NULL,1,2)");
        st.execute("CREATE TABLE "+prefix+"film(film_id INT PRIMARY KEY,title VARCHAR(8)) ENGINE=InnoDB");
        st.execute("INSERT INTO "+prefix+"film VALUES (1,'a'),(2,'a'),(3,NULL)");
        st.execute("CREATE TABLE "+prefix+"city(country_id INT,col1 INT,col2 INT) ENGINE=InnoDB");
        st.execute("INSERT INTO "+prefix+"city VALUES (1,1,0),(1,1,0),(2,0,1),(3,0,2),(4,3,0),(NULL,0,2),(5,NULL,NULL)");
        st.execute("CREATE TABLE "+prefix+"t1(id INT,tag VARCHAR(8)) ENGINE=InnoDB");
        st.execute("INSERT INTO "+prefix+"t1 VALUES (1,'a'),(1,'a'),(2,'b'),(NULL,'n')");
        st.execute("CREATE TABLE "+prefix+"t2(id INT) ENGINE=InnoDB");
        st.execute("INSERT INTO "+prefix+"t2 VALUES (1),(1),(NULL)");
        st.execute("GRANT SELECT ON "+DB+".* TO 'reader'@'%'");
    }
    private record Rows(List<String> labels,List<List<String>> data){}
    private static Rows rows(Connection c,String sql)throws SQLException{
        try(var st=c.createStatement();var r=st.executeQuery(sql)){
            var labels=new ArrayList<String>();
            for(int i=1;i<=r.getMetaData().getColumnCount();i++)labels.add(r.getMetaData().getColumnLabel(i));
            var data=new ArrayList<List<String>>();
            while(r.next()){
                var values=new ArrayList<String>();
                for(int i=1;i<=labels.size();i++)values.add(r.getString(i));
                data.add(values);
            }
            return new Rows(labels,data);
        }
    }
    private static Map<List<String>,Integer> multiset(Rows rows){
        var counts=new HashMap<List<String>,Integer>();
        for(var value:rows.data)counts.merge(value,1,Integer::sum);
        return counts;
    }
    private static void compare(Rows before,Rows after,boolean ordered,String id){
        assertEquals(before.labels,after.labels,id+" column labels");
        if(ordered)assertEquals(before.data,after.data,id+" ordered rows");
        else assertEquals(multiset(before),multiset(after),id+" row multiplicities");
    }
    static void verify(VerificationConnectionFactory reader,Path dir)throws Exception{
        var sdk=new MysqlAdvisor();
        try(var input=SoarRewriteFixtureIT.class.getResourceAsStream("/fixtures/soar-rewrite-13.json");
            var c=reader.open()){
            var source=JSON.readTree(Objects.requireNonNull(input));
            var artifact=JSON.createObjectNode().put("commit",source.get("commit").asText())
                    .put("schemaSource","local synthetic fixture").put("performance","未实测");
            var completed=artifact.putArray("cases");var lines=new HashSet<Integer>();
            c.setCatalog(DB);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);
            try(var st=c.createStatement()){
                st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
                for(var ref:source.get("cases")){
                    int line=ref.get("line").asInt();assertTrue(lines.add(line));
                    String id="SOAR ast/rewrite_test.go:"+line,sql=ref.get("original").asText();
                    var rule=StatementRewriteSequence.Rule.valueOf(ref.get("rule").asText());
                    var step=sdk.rewriteStatement(c,sql,Set.of(rule)).steps().getFirst();
                    var candidate=step.candidate().orElseThrow(()->new AssertionError(id+": "+step.reason()));
                    assertEquals("PENDING_VALIDATION",candidate.status(),id);
                    var before=rows(c,sql);
                    assertEquals(ref.get("rows").asInt(),before.data.size(),id+" fixture cardinality");
                    boolean ordered=rule==StatementRewriteSequence.Rule.HAVING; // ORDER BY the unique grouped state
                    compare(before,rows(c,candidate.candidateSql()),ordered,id);
                    String upstream=ref.get("upstream").asText();
                    if(!upstream.isEmpty())compare(before,rows(c,upstream),ordered,id+" upstream");
                    completed.addObject().put("line",line).put("input_sha256",ref.get("input_sha256").asText())
                            .put("candidateSql",candidate.candidateSql()).put("rows",before.data.size())
                            .put("comparison",ordered?"sequence":"multiset").put("upstreamSqlCompared",!upstream.isEmpty());
                }
                assertEquals(Set.of(218,222,226,508,513,518,594,602,720,734,738,742,746),lines);
            }finally{c.rollback();}
            Files.writeString(dir.resolve("soar-synthetic-rewrite-13.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(artifact));
        }
    }
}
