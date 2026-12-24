package advisor.core;

import java.nio.file.*;
import java.util.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SemiKeysTest {
    private static CreateTable table(String name,String key){
        return (CreateTable)OfflineInput.mutation("CREATE TABLE "+name+" (id "+key+", active tinyint) ENGINE=InnoDB");
    }
    private static final Map<String,CreateTable> DDL=Map.of("t1",table("t1","int"),"t2",table("t2","int"));
    private static SemiKeys parse(String sql){return new SemiKeys(SelectGuard.parseAutomaticSource(sql));}
    private static String build(SemiKeys shape){
        assertNull(shape.prove(DDL));
        return shape.build(new SqlRules.Matches(List.of(),List.of(),List.of()),MetadataReader.EMPTY).choices().getFirst().sql();
    }
    private static void reject(String sql){assertThrows(IllegalArgumentException.class,()->parse(sql),sql);}
    @Test void fixedInputs()throws Exception{
        reject("SELECT * FROM t1 WHERE id IN (SELECT id FROM t2);");
        reject("SELECT * FROM t1 WHERE id NOT IN (SELECT id FROM t2);");
        reject("SELECT * FROM t1 WHERE NOT EXISTS (SELECT id FROM t2 WHERE t1.id=t2.id);");
        var cases=Files.readAllLines(Path.of("benchmarks/business-sql/parity/direct/subquery-contexts.txt"));
        assertEquals(25,cases.size());
        for(int i=0;i<cases.size();i++){
            var sql=cases.get(i);
            if(i+1==6 || i+1==22){
                var target=build(parse(sql));
                assertTrue(target.startsWith("SELECT t1.id FROM t1 INNER JOIN (SELECT t2.id FROM t2 WHERE t2.id "+(i+1==6?"> 2":"= 1")+" GROUP BY t2.id)"));
                assertTrue(target.endsWith("ON t1.id = mpa_keys.id"));
            }else if(Set.of(1,2,4,9,12,17,25).contains(i+1)){
                var candidate=build(parse(sql));
                assertTrue(candidate.contains(" GROUP BY "));
                assertEquals(Set.of(9,12,25).contains(i+1),candidate.contains(" WHERE "));
            }else reject(sql);
        }
    }
    private static final String SQL="SELECT id AS label,a.id FROM t1 a WHERE id IN (SELECT b.id FROM t2 b WHERE active=1 AND b.id>=2)";
    @Test void qualifyInCurrentBlockThenGroupOnlyInnerKey(){
        var shape=parse(SQL);
        assertEquals(Set.of("id","active"),shape.refs().get("t2"));
        var target=build(shape);
        assertTrue(target.startsWith("SELECT a.id AS label, a.id FROM t1 a"));
        assertTrue(target.contains("WHERE b.active = 1 AND b.id >= 2 GROUP BY b.id"));
        for(String bad:List.of(target.replace(" GROUP BY b.id",""),target.replace("b.active = 1 AND ",""),
                target.replace("SELECT a.","SELECT DISTINCT a."),target.replace("label","other"),
                target.replace("mpa_keys.id","mpa_keys.active"),target.replace(">= 2","> 2")))
            assertThrows(IllegalArgumentException.class,()->shape.verify(bad));
    }
    @Test void noOuterFallbackOrShadowing(){
        for(String bad:List.of(SQL.replace("active","a.active"),SQL.replace("t1 a","t1 mpa_keys"),
                SQL.replace("t2 b","t2 a").replace("b.","a."),SQL.replace("t2","t1"),
                SQL.replace(">=2)",">=2 LIMIT 1)"),SQL.replace("b.id FROM","MAX(b.id) FROM"),
                SQL.replace("active=1","active IN (SELECT id FROM t3)")))reject(bad);
        assertNotNull(parse(SQL).prove(Map.of("t1",DDL.get("t1"),"t2",(CreateTable)OfflineInput.mutation("CREATE TABLE t2 (id int) ENGINE=InnoDB"))));
        for(String key:List.of("int unsigned","bigint","varchar(6)"))
            assertNotNull(parse(SQL).prove(Map.of("t1",DDL.get("t1"),"t2",table("t2",key))));
        assertEquals(AutomaticShape.Issue.FILTER_DOMAIN_UNPROVEN,parse(SQL.replace("active=1","active=128")).prove(DDL));
    }
    @Test void positiveMembership(){
        String prefix="SELECT id FROM t1 WHERE id IN (SELECT id FROM t2 WHERE ";
        for(String expr:List.of("id IN (1)","id IN (1,NULL)","id NOT IN (1,2)","active IN (1,2)",
                "id=1 OR active=2","id=1 OR t1.id=2","id=1 OR id>2","id IN ("+"1,".repeat(16)+"2)"))
            reject(prefix+expr+")");
        for(String expr:List.of("id=1 OR id=2","id IN (1,2)","id IN ("+"1,".repeat(15)+"2)")){
            var shape=parse(prefix+expr+")");
            var target=build(shape);
            for(String bad:List.of(target.replace(" GROUP BY t2.id",""),target.replace("2 GROUP","3 GROUP").replace("2) GROUP","3) GROUP"),
                    target.replace("t2.id","t1.id"),target.replace(" WHERE "," WHERE t2.id=2 AND ")))
                assertThrows(IllegalArgumentException.class,()->shape.verify(bad),bad);
        }
    }
    @Test void integerTokensNeverWrap(){
        for(String type:List.of("bigint","bigint unsigned")){
            var ddl=Map.of("t1","CREATE TABLE t1(id "+type+") ENGINE=InnoDB",
                    "t2","CREATE TABLE t2(id "+type+") ENGINE=InnoDB");
            for(String n:List.of("9223372036854775806","9223372036854775807","9223372036854775808",
                    "18446744073709551615","18446744073709551616")){
                String sql="SELECT id FROM t1 WHERE id IN (SELECT id FROM t2 WHERE id IN (1,"+n+"))";
                if(new java.math.BigInteger(n).bitLength()<=63)
                    assertTrue(AutomaticShape.parse(AutomaticShape.Kind.semiKeys,sql).proven(ddl));
                else assertThrows(IllegalArgumentException.class,()->AutomaticShape.parse(AutomaticShape.Kind.semiKeys,sql));
            }
        }
    }
    @Test void noNewAutomaticProjectionOrCrossBlockGuesses(){
        for(String projection:List.of("*","count(*)","distinct t1.id"))
            reject("select "+projection+" from t1 where t1.id in (select id from t2)");
        for(String inner:List.of("select id from t2 limit 1","select id from t2 group by id having count(*)>1",
                "select id from t2 union select id from t1","select id from t2 where id in (select id from t1)"))
            reject("select t1.id from t1 where t1.id in ("+inner+")");
    }
}
