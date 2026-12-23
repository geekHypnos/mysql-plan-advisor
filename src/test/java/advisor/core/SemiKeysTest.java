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
}
