package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import java.util.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import static advisor.mysql.MetadataRewriteParityIT.*;
import static org.junit.jupiter.api.Assertions.*;

/** Only literal fixture DDL runs as admin; both advisor routes use the reader. */
final class EffectiveControls {
    static void verify(Statement admin,Connection reader,ObjectNode out)throws Exception{
        var sdk=new MysqlAdvisor();
        admin.execute("CREATE TABLE qa_outer(id INT PRIMARY KEY,a INT,b INT)");
        admin.execute("INSERT INTO qa_outer VALUES(1,1,1),(2,1,2),(3,NULL,2),(4,3,3)");
        admin.execute("CREATE TABLE qa_inner(a INT,b INT, UNIQUE KEY uq(a))");
        admin.execute("INSERT INTO qa_inner VALUES(1,1),(2,2),(NULL,3),(NULL,4)");
        String q="SELECT x.a AS k FROM qa_outer x WHERE x.id>1 AND x.a IN (SELECT y.a FROM qa_inner y WHERE y.b=1 OR y.b=2)";
        var routes=out.putArray("membership");
        for(String ddl:List.of("","ALTER TABLE qa_inner DROP INDEX uq, ADD UNIQUE KEY pairkey(a,b)",
                "ALTER TABLE qa_inner DROP INDEX pairkey, ADD INDEX ix(a)")){
            if(!ddl.isEmpty())admin.execute(ddl);
            if(ddl.contains("ADD UNIQUE"))admin.execute("INSERT INTO qa_inner VALUES(1,2)");
            String candidate=sdk.joinMembership(reader,q).candidateSql();
            assertEquals(!ddl.isEmpty(),candidate.contains("GROUP BY"));
            check(rows(reader,q),rows(reader,candidate),false);
            routes.add(ddl.isEmpty()?"DIRECT":"GROUPED");
        }
        String pk=q.replace("qa_inner y","qa_outer y").replace("SELECT y.a","SELECT y.id");
        String direct=sdk.joinMembership(reader,pk).candidateSql();
        assertFalse(direct.contains("GROUP BY"));
        check(rows(reader,pk),rows(reader,direct),false);
        assertThrows(IllegalArgumentException.class,()->sdk.joinMembership(reader,q+" OR x.id=3"));
        for(String filter:List.of("y.b=99","y.a IS NULL","y.b>0","y.a=1"))
            for(String op:List.of("IN","NOT IN")){
                String sql="SELECT x.a FROM qa_outer x WHERE x.a "+op+" (SELECT y.a FROM qa_inner y WHERE "+filter+")";
                check(rows(reader,sql),rows(reader,sdk.joinMembership(reader,sql).candidateSql()),false);
            }
        out.put("nullAndEmpty",8);
        admin.execute("ALTER TABLE qa_inner DROP INDEX ix");
        String correlated="SELECT x.id FROM qa_outer x WHERE EXISTS (SELECT y.b FROM qa_inner y WHERE y.a=x.id AND y.b=1)";
        String joins="SELECT x.id FROM qa_outer x JOIN qa_inner y ON x.a=y.a JOIN qa_inner z ON x.b=z.b";
        for(String sql:List.of(correlated,joins)){
            var options=AnalyzeOptions.DEFAULT;
            var keys=sdk.reviewQueryIndexes(reader,sql,options).indexCandidates();
            assertEquals(keys,sdk.prepareWorkloadQueryIndexes(sql,options).inspectForWorkload(reader).indexCandidates());
            var names=keys.stream().map(k->k.table()+":"+String.join(",",k.columns())).toList();
            if(sql.equals(correlated))assertEquals(List.of("qa_inner:a,b"),names);
            else assertEquals(List.of("qa_inner:a","qa_inner:b","qa_outer:a","qa_outer:b"),names);
            var result=out.putArray(sql.equals(correlated)?"correlated":"edges");
            names.forEach(result::add);
        }
        var steps=List.of("CREATE TABLE qa_old(a INT,b INT, KEY ix(a,b))",
                "ALTER TABLE qa_old RENAME COLUMN b TO c","ALTER TABLE qa_old DROP COLUMN a",
                "RENAME TABLE qa_old TO qa_keep","CREATE TABLE qa_old(c INT)",
                "DROP TABLE qa_keep","CREATE TABLE qa_keep(c INT)");
        var history=out.putArray("catalog");
        for(int i=0;i<steps.size();i++){
            admin.execute(steps.get(i));
            String table=i==3 || i>=5?"qa_keep":"qa_old";
            String column=i<2?"a":"c";
            var probe=new OrderedIndexProbe(i,"SELECT "+column+" FROM "+table+" WHERE "+column+"=1",AnalyzeOptions.DEFAULT);
            var projected=probe.review(steps);
            assertEquals(i==5?"TABLE_NOT_DECLARED":i<4?"NO_NEW_CANDIDATE":"CANDIDATE_GENERATED",projected.reasonCode());
            if(i==5){
                assertEquals(1146,assertThrows(SQLException.class,()->admin.executeQuery("SHOW INDEX FROM qa_keep")).getErrorCode());
            }else{
                var actual=new TreeMap<Integer,String>();
                try(var r=admin.executeQuery("SHOW INDEX FROM "+table)){
                    while(r.next()){
                        assertEquals("ix",r.getString("Key_name"));assertNull(r.getObject("Sub_part"));
                        actual.put(r.getInt("Seq_in_index"),r.getString("Column_name"));
                    }
                }
                assertEquals(List.of(List.of("a","b"),List.of("a","c"),List.of("c"),List.of("c"),List.of(),List.of(),List.of()).get(i),
                        List.copyOf(actual.values()));
                assertEquals(projected.candidates().isEmpty(),sdk.reviewQueryIndexes(reader,probe.query(),probe.options()).indexCandidates().isEmpty());
            }
            history.add(projected.reasonCode());
        }
    }
}
