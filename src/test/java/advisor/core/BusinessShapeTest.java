package advisor.core;

import java.util.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class BusinessShapeTest {
    static final String DT="DATE(a.created_at)='2024-02-29'";
    static final String THREE="SELECT a.id,c.id FROM orders a INNER JOIN tags b ON a.state=b.k INNER JOIN regions c ON b.region_id=c.id WHERE "+DT;
    static final String TAG="CREATE TABLE tags(k INT,region_id INT) ENGINE=InnoDB";
    static final String REGION="CREATE TABLE regions(id INT) ENGINE=InnoDB";
    static AutomaticShape parse(String kind,String sql){return AutomaticShape.parse(AutomaticShape.Kind.valueOf(kind),sql);}
    static OptimizationCandidates options(AutomaticShape shape,boolean valid){
        return analysis(shape,valid).alternatives();
    }
    public static MysqlAdvisor.AutomaticAnalysis control(){return analysis(parse("join3",THREE),true);}
    static MysqlAdvisor.AutomaticAnalysis analysis(AutomaticShape shape,boolean valid){
        var md=new MetadataReader(Map.of("orders",Map.of("id","int","created_at","datetime","state","int"),
                "staff",Map.of("id","int","manager_id","int","created_at","datetime"),
                "tags",Map.of("k","int","region_id","int"),"regions",Map.of("id","int")),Map.of(),List.of());
        var a=MysqlAdvisor.assess(shape.query(),JsonPlanParser.parse("{\"query_block\":{\"message\":\"test\"}}"),AnalyzeOptions.DEFAULT,md);
        return new MysqlAdvisor.AutomaticAnalysis(new MysqlAdvisor.PlannedAnalysis(a.report(),"{\"query_block\":{\"message\":\"test\"}}",0),
                shape.alternatives(a.matches(),md,valid));
    }
    static void rejects(String kind)throws Exception{
        for(var line:Files.readAllLines(Path.of("benchmarks/business-sql/auto-optimize/business-v04.tsv"))){
            var v=line.split("\t");
            if(v[1].equals(kind)&&v[3].equals("SOURCE_OUTSIDE_COMPARE_SHAPE"))
                assertThrows(IllegalArgumentException.class,()->parse(kind,v[2]),v[0]);
        }
    }
    static void date(AutomaticShape shape,String alias){
        var sql=shape.query().sql();
        var choices=options(shape,true).choices();
        assertEquals(1,choices.size());
        var c=choices.getFirst();
        var edit=c.edits().getFirst();
        assertEquals("DATE_EQ_TO_RANGE",edit.rule());
        String predicate=DT.replace("a.",alias+".");
        assertEquals(predicate,sql.substring(edit.span().start(),edit.span().end()));
        assertEquals(sql.replace(predicate,"("+alias+".created_at >= '2024-02-29' AND "+alias+".created_at < '2024-03-01')"),c.sql());
        assertTrue(options(shape,false).choices().isEmpty());
    }
    @Test void threeTableDate()throws Exception{
        assertThrows(IllegalArgumentException.class,()->parse("join",THREE));
        var shape=parse("join3",THREE);
        var ddl=new HashMap<>(Map.of("orders",AutomaticShapeTest.DDL,"tags",TAG,"regions",REGION));
        assertTrue(shape.proven(ddl));
        date(shape,"a");
        date(parse("join3",THREE.replace("b.region_id=c.id","c.id=a.id")),"a");
        for(var bad:List.of("INT UNSIGNED","BIGINT","VARCHAR(5)")){
            ddl.put("regions",REGION.replace("INT",bad));
            assertFalse(shape.proven(ddl),bad);
            assertEquals(AutomaticShape.Issue.KEY_DOMAIN_MISMATCH,shape.definitionIssue(ddl));
        }
        ddl.put("regions","CREATE VIEW regions AS SELECT 1 AS id");
        assertFalse(shape.proven(ddl));
        ddl.remove("regions");
        assertFalse(shape.proven(ddl));
        rejects("join3");
    }
    @Test void selfKeepsBothRoles()throws Exception{
        String sql="SELECT e.id,m.id FROM staff e INNER JOIN staff m ON e.manager_id=m.id WHERE "+DT.replace("a.","e.");
        assertThrows(IllegalArgumentException.class,()->parse("join",sql));
        var shape=parse("self",sql);
        assertEquals("staff",shape.dateTable());
        String ddl="CREATE TABLE staff(id INT,manager_id INT,created_at DATETIME(6)) ENGINE=InnoDB";
        assertTrue(shape.proven(Map.of("staff",ddl)));
        assertFalse(shape.proven(Map.of("staff",ddl.replace("manager_id","missing"))));
        date(shape,"e");
        assertThrows(IllegalArgumentException.class,()->parse("self",sql.replace(" INNER JOIN staff m ON e.manager_id=m.id","")));
        assertThrows(IllegalArgumentException.class,()->parse("self",sql.replace("staff m","tags m")));
        rejects("self");
    }
    @Test void outerUsesPreservedDateOwner()throws Exception{
        String left=AutomaticShapeTest.JOIN.replace("INNER","LEFT");
        String right=left.replace("orders a LEFT JOIN tags b","tags b RIGHT JOIN orders a");
        for(var sql:List.of(left,right)){
            var shape=parse("outer",sql);
            assertEquals("orders",shape.dateTable());
            date(shape,"a");
            var other=TAG.replace("k INT","created_at DATETIME,k INT");
            assertTrue(shape.proven(Map.of("orders",AutomaticShapeTest.DDL,"tags",other)));
            assertFalse(shape.proven(Map.of("orders",AutomaticShapeTest.DDL.replace("DATETIME","TIMESTAMP"),"tags",other)));
            assertThrows(IllegalArgumentException.class,()->parse("outer",sql.replace("DATE(a","DATE(b")));
        }
        rejects("outer");
    }
    @Test void existsRemovesInnerDuplicatesOnly()throws Exception{
        String sql="SELECT a.id FROM orders a WHERE EXISTS (SELECT 1 FROM tags b WHERE b.k=a.state)";
        assertThrows(IllegalArgumentException.class,()->parse("semi",sql));
        for(String source:List.of(sql,sql.replace("b.k=a.state","a.state=b.k"))){
            var shape=parse("exists",source);
            var c=options(shape,false).choices().getFirst();
            assertEquals("SELECT a.id FROM orders a INNER JOIN (SELECT b.k FROM tags b GROUP BY b.k) mpa_keys ON a.state = mpa_keys.k",c.sql());
            var edit=c.edits().getFirst();
            assertEquals("POSITIVE_EXISTS_SEMIJOIN",edit.rule());
            assertEquals(0,edit.blockId());
            assertEquals(source.substring(source.indexOf("EXISTS")),source.substring(edit.span().start(),edit.span().end()));
            assertFalse(shape.proven(Map.of("orders",AutomaticShapeTest.DDL,"tags",TAG.replace("k INT","k INT UNSIGNED"))));
        }
        rejects("exists");
    }
    @Test void samePhysicalTablesAreNotCandidateAuthorization(){
        var never=(java.sql.Connection)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{java.sql.Connection.class},(p,m,args)->{throw new AssertionError("unexpected JDBC "+m);});
        var sdk=new MysqlAdvisor();
        String self="SELECT e.id,m.id FROM staff e INNER JOIN staff m ON e.manager_id=m.id WHERE "+DT.replace("a.","e.");
        var prepared=sdk.prepareAutomatic(self,AnalyzeOptions.DEFAULT,AutomaticShape.Kind.self);
        var target=options(prepared.extension(),true).choices().getFirst().sql();
        for(String changed:List.of("SELECT e.id FROM staff e",
                target.replace("e.manager_id=m.id","m.manager_id=e.id"),target.replace("e.id,m.id","m.id,e.id"),
                target.replace("e.created_at","m.created_at"),target.replace("2024-03-01","2024-03-02"))){
            assertThrows(IllegalArgumentException.class,()->prepared.explainGenerated(never,changed));
        }
        var exists=sdk.prepareAutomatic("SELECT a.id FROM orders a WHERE EXISTS (SELECT 1 FROM tags b WHERE b.k=a.state)",
                AnalyzeOptions.DEFAULT,AutomaticShape.Kind.exists);
        var sql=options(exists.extension(),false).choices().getFirst().sql();
        for(String changed:List.of(sql.replace(" GROUP BY b.k",""),sql.replace("a.state","a.id"),sql.replace("b.k","b.region_id")))
            assertThrows(IllegalArgumentException.class,()->exists.explainGenerated(never,changed));
    }
}
