package advisor.mysql;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class AlterLobReviewTest {
    final StarExpansionTest f=new StarExpansionTest();
    @Test void countsResultingDefinitionNotJustAddedColumns(){
        f.ddl="CREATE TABLE `t` (`a` tinytext, b longblob, n int)";
        String sql="ALTER TABLE `db`.`t` DROP COLUMN A, MODIFY COLUMN n MEDIUMTEXT, ADD c BLOB;";
        var hit=f.sdk.reviewAlterLobCount(f.connection(),sql).getFirst();
        assertEquals("COL.007",hit.code());
        var e=hit.evidence().getFirst();
        assertEquals(3,e.value());assertEquals("`db`.`t`",sql.substring(e.span().start(),e.span().end()));
        assertEquals(List.of("SHOW CREATE TABLE `db`.`t`"),f.calls);assertEquals(2,f.closed);
    }
    @Test void upstreamConfiguredThresholdProjectsOnlyTheTwoSourceFixtures(){
        var limits=new advisor.core.ReviewLimits(java.util.Map.of(advisor.core.ReviewLimits.Limit.LOB_COLUMNS,1));
        f.definitions=java.util.Map.of("SHOW CREATE TABLE `t1`","CREATE TABLE t1 (id int, title text);",
                                      "SHOW CREATE TABLE `t2`","CREATE TABLE t2 (id int, title text);");
        var positive=f.sdk.reviewAlterLobCount(f.connection(),"alter table t1 add column other text;",limits);
        assertEquals("COL.007",positive.getFirst().code());
        assertTrue(f.sdk.reviewAlterLobCount(f.connection(),"alter table t2 add column col varchar(10);",limits).isEmpty());
        assertEquals(List.of("SHOW CREATE TABLE `t1`","SHOW CREATE TABLE `t2`"),f.calls);
    }
    @Test void changeColumnProjectsNewTypeAndChecksDestinationWithoutSubmittingAlter(){
        f.ddl="CREATE TABLE t(old_name INT, a LONGTEXT, b TINYBLOB)";
        var prepared=f.sdk.prepareWorkloadMetadata("ALTER TABLE t CHANGE COLUMN old_name new_name MEDIUMTEXT NOT NULL");
        assertTrue(f.calls.isEmpty());
        assertEquals(3,prepared.inspect(f.connection()).getFirst().evidence().getFirst().value());
        assertTrue(f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t CHANGE a renamed VARCHAR(20)").isEmpty());
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t CHANGE old_name b BLOB"));
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t CHANGE missing dest BLOB"));
        assertEquals(java.util.Collections.nCopies(4,"SHOW CREATE TABLE `t`"),f.calls);
    }
    @Test void changingAndReusingNameInSameBatchIsRejectedBeforeMetadataRead(){
        assertThrows(IllegalArgumentException.class,()->f.sdk.prepareWorkloadMetadata("ALTER TABLE t CHANGE a b TEXT, MODIFY b INT"));
        assertThrows(IllegalArgumentException.class,()->f.sdk.prepareWorkloadMetadata("ALTER TABLE t CHANGE a b TEXT DEFAULT ?"));
        assertTrue(f.calls.isEmpty());
    }
    @Test void positionedColumnsMatchFixedResultDefinitionCounts() throws Exception{
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var codes=new java.util.HashMap<String,String>();
        for(String line:java.nio.file.Files.readAllLines(java.nio.file.Path.of("benchmarks/business-sql/parity/direct/lob-counter.jsonl"))){
            var c=mapper.readTree(line);codes.put(c.get("resultingDefinition").asText(),c.get("code").asText());
        }
        f.ddl="CREATE TABLE t(id INT, old_a TEXT, old_b BLOB)";
        var examples=java.util.Map.of(
                "ADD new_lob LONGTEXT AFTER `ID`","CREATE TABLE t(id INT, new_lob LONGTEXT, old_a TEXT, old_b BLOB)",
                "ADD COLUMN new_lob TEXT FIRST","CREATE TABLE t(new_lob TEXT, id INT, old_a TEXT, old_b BLOB)",
                "ADD new_lob VARCHAR(40) AFTER old_a","CREATE TABLE t(id INT, old_a TEXT, new_lob VARCHAR(40), old_b BLOB)");
        for(var e:examples.entrySet()){
            var hits=f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t "+e.getKey());
            assertEquals(codes.get(e.getValue()),hits.isEmpty()?"OK":hits.getFirst().code());
        }
        assertEquals(java.util.Collections.nCopies(3,"SHOW CREATE TABLE `t`"),f.calls);
    }
    @Test void afterIsNotIgnoredWhenItsColumnIsMissingOrMovedOntoItself(){
        f.ddl="CREATE TABLE t(id INT, a TEXT, b BLOB)";
        for(String clause:List.of("ADD c TEXT AFTER missing","MODIFY a TEXT AFTER a","CHANGE a new_a TEXT AFTER new_a",
                "DROP COLUMN b, ADD c TEXT AFTER b"))
            assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t "+clause),clause);
        assertEquals(java.util.Collections.nCopies(4,"SHOW CREATE TABLE `t`"),f.calls);
        for(String clause:List.of("ADD c TEXT AFTER ?","ADD c TEXT FIRST AFTER id","ADD c TEXT AFTER id; DELETE FROM t"))
            assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t "+clause),clause);
        assertEquals(4,f.calls.size());
    }
    @Test void groupedAddCountsEachColumnAndDoesNotSplitTypeArguments(){
        f.ddl="CREATE TABLE t(id INT, history TEXT)";
        var limits=new advisor.core.ReviewLimits(java.util.Map.of(advisor.core.ReviewLimits.Limit.LOB_COLUMNS,2));
        String sql="ALTER TABLE t ADD COLUMN (title TEXT, payload BLOB, price DECIMAL(12,2)), ADD label VARCHAR(40)";
        var result=f.sdk.prepareWorkloadMetadata(sql,limits).inspect(f.connection());
        assertEquals("COL.007",result.getFirst().code());
        assertEquals(3,result.getFirst().evidence().getFirst().value());
        assertTrue(f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t ADD (price DECIMAL(12,2), payload BLOB)",limits).isEmpty());
        assertEquals(List.of("SHOW CREATE TABLE `t`","SHOW CREATE TABLE `t`"),f.calls);
    }
    @Test void groupedAddMustAdmitEveryColumnBeforeReadingDefinition(){
        for(String sql:List.of("ALTER TABLE t ADD (a TEXT, A BLOB)","ALTER TABLE t ADD (a TEXT, v INT DEFAULT ?)",
                "ALTER TABLE t ADD (a TEXT, v DECIMAL(2,3))","ALTER TABLE t ADD (a TEXT), CHANGE a b INT"))
            assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql),sql);
        assertTrue(f.calls.isEmpty());
    }
    @Test void exactlyTwoAfterDropDoesNotWarn(){
        f.ddl="CREATE TABLE t(a TEXT,b BLOB,c LONGTEXT)";
        assertTrue(f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t DROP COLUMN c").isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"SELECT * FROM t","ALTER TABLE t ADD c TEXT, RENAME TO u",
        "ALTER TABLE t ADD c TEXT; DROP TABLE t","ALTER TABLE t ADD c TEXT DEFAULT ?","ALTER TABLE t ADD c TEXT /*!80000 INVISIBLE */",
        "ALTER TABLE t ADD c text, DROP COLUMN C"})
    void unsupportedSyntaxNeverReachesJdbc(String sql){
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql));
        assertTrue(f.calls.isEmpty());
    }
    @Test void noPartialVerdictOnConflictOrMissingDefinition(){
        String sql="ALTER TABLE t ADD b TEXT";
        f.ddl="CREATE TABLE t(B int)";
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql));
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),"ALTER TABLE t DROP COLUMN x"));
        f.temporary=true;
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql));
        f.temporary=false;f.ddl=null;
        assertThrows(IllegalArgumentException.class,()->f.sdk.reviewAlterLobCount(f.connection(),sql));
        assertEquals(8,f.closed);
    }
}
