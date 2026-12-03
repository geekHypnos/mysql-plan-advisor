package advisor.mysql;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.sql.SQLException;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class InsertColumnsTest {
    final StarExpansionTest fixture=new StarExpansionTest();

    @ParameterizedTest @ValueSource(strings={"(1,'🐱,?')","(1,'x'),(2,NULL)"})
    void namesColumnsInServerOrderWithoutWriting(String tuples) throws SQLException {
        String sql="INSERT INTO db.t /* values */ VALUES "+tuples+";";
        var r=fixture.sdk.nameInsertColumns(fixture.connection("z","order"),sql);
        assertEquals(sql.replace("db.t","db.t (`z`, `order`)"),r.candidateSql());
        assertEquals("db.t",r.evidence().getFirst().value());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`","SELECT * FROM `db`.`t` LIMIT 0"),fixture.calls);
        assertEquals(4,fixture.closed);
    }
    @ParameterizedTest @ValueSource(strings={"insert into t(a) values (1)","insert into t values (?)",
        "insert into t values (1),(2,3)","insert into t select * from u","insert into t select u.* from u",
        "replace into t select ? from u","insert into t select 1 union select ?",
        "insert into t select id from u union select * from v","insert into t select 1 union select 1,2","insert into t select id from u for update",
        "insert into t select id from u on duplicate key update a=2","replace into t(a) values (2)",
        "replace into t set z=1","insert ignore into t select id from u","insert into t values (1) on duplicate key update a=2",
        "insert into t values (1); delete from u","insert into t values ((select 1))"})
    void rejectsBeforeJdbc(String sql){
        assertThrows(IllegalArgumentException.class,()->fixture.sdk.nameInsertColumns(fixture.connection("z"),sql));
        assertTrue(fixture.calls.isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"INSERT INTO db.t (SELECT 1,2 UNION ALL SELECT 3,4)",
        "REPLACE INTO db.t SELECT a,b FROM u UNION SELECT x,y FROM v ORDER BY a LIMIT 2",
        "INSERT INTO db.t SELECT 42, '🐱?'",
        "INSERT INTO db.t SELECT u.b, u.a FROM u WHERE u.id>=1 ORDER BY u.id;",
        "REPLACE INTO db.t SELECT s.b, s.a FROM source_table s",
        "REPLACE INTO db.t VALUES (1,'x'),(2,'y')"})
    void preservesSourceAndReadsOnlyTarget(String sql) throws SQLException {
        var r=fixture.sdk.nameInsertColumns(fixture.connection("z","a"),sql);
        assertEquals(sql.replace("db.t","db.t (`z`, `a`)"),r.candidateSql());
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`","SELECT * FROM `db`.`t` LIMIT 0"),fixture.calls);
        assertEquals("db.t",r.evidence().getFirst().value());
    }
    @Test void sourceWidthMismatchDoesNotTruncateDestinationColumns(){
        assertThrows(IllegalArgumentException.class,()->fixture.sdk.nameInsertColumns(fixture.connection("z","a"),
                "INSERT INTO t SELECT id FROM u"));
        assertEquals(2,fixture.calls.size());
    }
    @Test void shadowedReplaceDestinationYieldsNoCandidate(){
        fixture.temporary=true;
        assertThrows(IllegalArgumentException.class,()->fixture.sdk.nameInsertColumns(fixture.connection("z"),
                "REPLACE INTO t SELECT id FROM u"));
        assertEquals(List.of("SHOW CREATE TABLE `t`"),fixture.calls);
    }
    @ParameterizedTest @ValueSource(strings={"insert into film values(1,2,3,4,5)","insert into sakila.film values(1,2)",
            "replace into sakila.film select id from tb","replace into sakila.film select id, title, description from tb"})
    void previewRequiresExplicitTargetMappingNotInferredFromArity(String sql) throws SQLException {
        var names=List.of("film_id","title","description","release_year","language_id","original_language_id","rental_duration");
        int n=sql.endsWith("(1,2,3,4,5)")?5:sql.endsWith("(1,2)")?2:sql.contains("id, title")?3:1;
        var expected=names.subList(0,n);
        var r=fixture.sdk.previewInsertPrefix(fixture.connection(names.toArray(String[]::new)),sql,expected);
        assertEquals(sql.replace("film ", "film ("+String.join(", ",expected.stream().map(k->"`"+k+"`").toList())+") "),r.candidateSql());
        assertEquals("WRITE_REPAIR_PREVIEW_ONLY",r.status());
        assertEquals(sql.contains("sakila")?"sakila.film":"film",r.evidence().getFirst().value());
        assertEquals(2,fixture.calls.size());assertTrue(fixture.calls.getLast().endsWith(" LIMIT 0"));
        assertFalse(r.preconditions().isEmpty());
    }
    @Test void wrongAbsentOrUnneededMappingNeverProducesShortWrite(){
        String sql="INSERT INTO t VALUES(1,2)";
        for(var names:List.of(List.<String>of(),List.of("a"),List.of("a","A"),List.of("a","b?"))){
            assertThrows(IllegalArgumentException.class,()->fixture.sdk.previewInsertPrefix(fixture.connection("a","b","c"),sql,names));
            assertTrue(fixture.calls.isEmpty());
        }
        for(var cols:List.of(new String[]{"b","a","c"},new String[]{"a","b"},new String[]{"a"})){
            assertThrows(IllegalArgumentException.class,()->fixture.sdk.previewInsertPrefix(fixture.connection(cols),sql,List.of("a","b")));
        }
        fixture.temporary=true;fixture.calls.clear();
        assertThrows(IllegalArgumentException.class,()->fixture.sdk.previewInsertPrefix(fixture.connection("a","b","c"),sql,List.of("a","b")));
        assertEquals(List.of("SHOW CREATE TABLE `t`"),fixture.calls);
    }
    @Test void neverRunsSourceOrLooksUpDestinationForUnboundOrUnrecognizedInput(){
        for(String q:List.of("INSERT INTO t VALUES (?)","REPLACE INTO t SELECT * FROM u","INSERT INTO t(id) VALUES(1)",
                "INSERT INTO t VALUES(1),(1,2)","INSERT INTO t VALUES(1); DELETE FROM t")){
            assertThrows(IllegalArgumentException.class,()->fixture.sdk.previewInsertPrefix(fixture.connection("id","a"),q,List.of("id")));
            assertTrue(fixture.calls.isEmpty());
        }
    }
    @Test void metadataMustMatch(){
        assertThrows(IllegalArgumentException.class,()->fixture.sdk.nameInsertColumns(fixture.connection("z","a"),"insert into t values(1)"));
        fixture.temporary=true;
        assertThrows(IllegalArgumentException.class,()->fixture.sdk.nameInsertColumns(fixture.connection("z"),"insert into t values(1)"));
        assertEquals(3,fixture.calls.size());
    }
}
