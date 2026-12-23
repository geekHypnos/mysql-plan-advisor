package advisor.core;

import java.nio.file.*;
import java.util.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JoinKeysTest {
    private static final String HEAD="select x.id from t x join u y on x.id=y.id where ";
    private static CreateTable table(String name,String key){
        return (CreateTable)OfflineInput.mutation("CREATE TABLE "+name+" (id "+key+", k tinyint, active int, tenant int) ENGINE=InnoDB");
    }
    private static final Map<String,CreateTable> DDL=Map.of("t",table("t","int"),"u",table("u","int"),"v",table("v","int"));
    private String build(String sql){
        var source=SelectGuard.parseAutomaticSource(sql);
        var shape=new JoinKeys(source);
        assertNull(shape.prove(DDL));
        var types=Map.of("id","int","k","tinyint","active","int","tenant","int");
        var md=new MetadataReader(Map.of("t",types,"u",types,"v",types),Map.of(),List.of());
        var matches=SqlRules.run(source,ColumnResolver.resolve(source,md.columns()),AnalyzeOptions.DEFAULT,md);
        var c=shape.build(matches,md).choices().getFirst();
        assertSame(matches.orToIn().getFirst().predicate().span(),c.edits().getFirst().span());
        assertEquals("OR_EQ_TO_IN",c.edits().getFirst().rule());
        return c.sql();
    }
    private void reject(String sql){
        assertThrows(IllegalArgumentException.class,()->new JoinKeys(SelectGuard.parseAutomaticSource(sql)),sql);
    }
    @Test void fixedInputs()throws Exception{
        var cases=Files.readAllLines(Path.of("benchmarks/business-sql/parity/direct/or-join-cases.txt"));
        assertEquals(20,cases.size());
        for(int i=0;i<cases.size();i++){
            String sql=cases.get(i);
            switch(i+1){
                case 1 -> assertEquals(HEAD+"x.k IN (1, 4)",build(sql));
                case 12 -> assertEquals(HEAD+"x.k IN (1, 4, 3)",build(sql));
                case 14 -> assertTrue(build(sql).endsWith("x.id IN (2, 2)"));
                default -> reject(sql);
            }
        }
    }
    @Test void onlyChangesOneRegion(){
        String sql="SELECT x.id,y.k AS flag FROM t x JOIN u y ON y.id=x.id AND y.tenant=x.tenant "+
                "INNER JOIN v z ON y.id=z.id WHERE x.active=1 AND (1=y.k OR y.k=4) AND z.k=7";
        var candidate=build(sql);
        assertEquals(sql.replace("1=y.k OR y.k=4","y.k IN (1, 4)"),candidate);
        var shape=new JoinKeys(SelectGuard.parseAutomaticSource(sql));
        for(String bad:List.of(candidate.replace("1, 4","4, 4"),candidate.replace("z.k=7","z.k=8"),
                candidate.replace("flag","other"),candidate.replace("x.tenant","x.id")))
            assertThrows(IllegalArgumentException.class,()->shape.verify(bad));
    }
    @Test void outOfScope(){
        for(String part:List.of("x.k=1 or x.k='2'","x.k=1 or x.k=null","x.k=1 or x.k in (2)",
                "(x.k=1 or x.k=2) and (y.id=1 or y.id=2)","x.k=1 or x.k=2 and y.id=2",
                "(x.k=1 or x.k=2) and date(y.dt)='2026-01-01'","k=1 or k=2"))reject(HEAD+part);
        for(String on:List.of("x.id=z.id join v z on z.id=y.id","x.id=x.k","x.id=y.id and y.k=x.id",
                "x.id=y.id join v z on x.id=z.id and y.k=z.k","x.id=y.id join v z on x.id=y.k"))
            reject(HEAD.replace("x.id=y.id",on)+"x.k=1 or x.k=2");
    }
    @Test void domains(){
        var shape=new JoinKeys(SelectGuard.parseAutomaticSource(HEAD+"x.k=1 or x.k=127"));
        for(String key:List.of("bigint","int unsigned","varchar(5)"))
            assertNotNull(shape.prove(Map.of("t",DDL.get("t"),"u",table("u",key))));
        assertEquals(AutomaticShape.Issue.FILTER_DOMAIN_UNPROVEN,new JoinKeys(SelectGuard.parseAutomaticSource(HEAD+"x.k=1 or x.k=128")).prove(DDL));
    }
}
