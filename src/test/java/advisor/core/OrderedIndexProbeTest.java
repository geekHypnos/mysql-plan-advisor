package advisor.core;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OrderedIndexProbeTest {
    final List<String> ddl=List.of("CREATE TABLE t(id INT PRIMARY KEY)","ALTER TABLE t ADD COLUMN state INT NOT NULL",
            "CREATE INDEX idx_state ON t(state)","DROP INDEX idx_state ON t","ALTER TABLE t DROP COLUMN state");
    OrderedIndexProbe.Result probe(int at){return new OrderedIndexProbe(at,"SELECT id FROM t WHERE state=7",AnalyzeOptions.DEFAULT).review(ddl);}
    @Test void usesDictionaryAtTheChosenStepNotTheFinalOrInitialSchema(){
        assertEquals("COLUMN_NOT_BOUND",probe(0).reasonCode());
        assertEquals(List.of("state"),probe(1).candidates().getFirst().columns());
        assertEquals("NO_NEW_CANDIDATE",probe(2).reasonCode());
        assertEquals(List.of("state"),probe(3).candidates().getFirst().columns());
        assertEquals("COLUMN_NOT_BOUND",probe(4).reasonCode());
    }
    @Test void renamesAndDroppingAnIndexedColumnPreserveRemainingKeyParts(){
        var changes=List.of("CREATE TABLE t(a INT,b INT,c INT,KEY ix(a,b))","ALTER TABLE t RENAME COLUMN b TO updated",
                "ALTER TABLE t RENAME TO u","ALTER TABLE u DROP COLUMN a");
        var finalProbe=new OrderedIndexProbe(3,"SELECT c FROM u WHERE updated=8",AnalyzeOptions.DEFAULT);
        assertEquals("NO_NEW_CANDIDATE",finalProbe.review(changes).reasonCode());
        assertEquals("COLUMN_NOT_BOUND",new OrderedIndexProbe(3,"SELECT c FROM u WHERE a=1",AnalyzeOptions.DEFAULT).review(changes).reasonCode());
        assertEquals("TABLE_NOT_DECLARED",new OrderedIndexProbe(2,"SELECT c FROM t WHERE b=1",AnalyzeOptions.DEFAULT).review(changes).reasonCode());
    }
    @Test void textPrefixUsesDeclaredCharsetNotServerDefault(){
        var ddl=List.of("CREATE TABLE t(id INT, tag VARCHAR(400) CHARACTER SET utf8mb4)",
                "CREATE INDEX ix_tag ON t(tag(191))");
        var first=new OrderedIndexProbe(0,"SELECT id FROM t WHERE tag='x'",AnalyzeOptions.DEFAULT).review(ddl);
        assertEquals(191,first.candidates().getFirst().prefixLengths().get("tag"));
        assertEquals("NO_NEW_CANDIDATE",new OrderedIndexProbe(1,"SELECT id FROM t WHERE tag='x'",AnalyzeOptions.DEFAULT).review(ddl).reasonCode());
        var unknown=List.of("CREATE TABLE t(id INT, tag VARCHAR(400))");
        assertEquals("COLUMN_WIDTH_OR_DOMAIN_UNKNOWN",new OrderedIndexProbe(0,"SELECT id FROM t WHERE tag='x'",AnalyzeOptions.DEFAULT).review(unknown).reasonCode());
    }
    @Test void laterErrorsDoNotPoisonEarlierCheckpointsAndInvalidPrecisionsDoNotProduceCandidates(){
        var ddl=List.of("CREATE TABLE t(id INT,price DECIMAL(12,2),created_at DATETIME(3))","ALTER TABLE t ADD id INT");
        var p=new OrderedIndexProbe(0,"SELECT id FROM t WHERE price>19",AnalyzeOptions.DEFAULT);
        assertEquals(List.of("price"),p.review(ddl).candidates().getFirst().columns());
        assertEquals("COLUMN_WIDTH_OR_DOMAIN_UNKNOWN",p.review(List.of("CREATE TABLE t(id INT,price DECIMAL(2,5))")).reasonCode());
    }
    @Test void canSeedFromCanonicalShowCreateWithoutUsingAnImplicitCharset(){
        String snapshot="CREATE TABLE `t` (\n `id` int NOT NULL AUTO_INCREMENT,\n `tag` varchar(400) DEFAULT NULL,\n PRIMARY KEY (`id`),\n KEY `ix` (`tag`(191))\n) ENGINE=InnoDB AUTO_INCREMENT=81 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
        var p=new OrderedIndexProbe(0,"SELECT id FROM t WHERE tag='x'",AnalyzeOptions.DEFAULT);
        assertEquals("NO_NEW_CANDIDATE",p.review(List.of(snapshot)).reasonCode());
    }
    @Test void noGuessingFromUnknownHistoryOrFailedDdl(){
        var probe=new OrderedIndexProbe(1,"SELECT id FROM t WHERE id=1",AnalyzeOptions.DEFAULT);
        assertTrue(probe.review(List.of(ddl.getFirst(),"ALTER TABLE t RENAME TO u")).candidates().isEmpty());
        var failed=probe.review(List.of(ddl.getFirst(),"ALTER TABLE t ADD id INT"));
        assertEquals("COLUMN_ALREADY_DECLARED",failed.reasonCode());assertEquals(1060,failed.correspondingMysqlErrno());assertEquals(1,failed.stoppedAt());
        assertThrows(IllegalArgumentException.class,()->probe.review(List.of(ddl.getFirst())));
    }
    @Test void renameKeepsCoverageUntilExplicitDrop(){
        var history=List.of("CREATE TABLE t(a INT,b INT)","ALTER TABLE t ADD INDEX ix(a)",
                "ALTER TABLE t RENAME INDEX ix TO iy","ALTER TABLE t DROP INDEX iy");
        for(int i=0;i<4;i++){
            var r=new OrderedIndexProbe(i,"SELECT b FROM t WHERE a=1",AnalyzeOptions.DEFAULT).review(history);
            if(i==0||i==3)assertEquals(List.of("a"),r.candidates().getFirst().columns());
            else assertEquals("NO_NEW_CANDIDATE",r.reasonCode());
        }
    }
    @Test void reusedNameNeverInheritsAnOldKey(){
        var create="CREATE TABLE t(a INT, KEY ix(a))";
        var probe=new OrderedIndexProbe(2,"SELECT a FROM t WHERE a=1",AnalyzeOptions.DEFAULT);
        for(String change:List.of("RENAME TABLE t TO prev","DROP TABLE t")){
            var history=List.of(create,change,"CREATE TABLE t(a INT)");
            assertEquals("CANDIDATE_GENERATED",probe.review(history).reasonCode());
            assertEquals("NO_NEW_CANDIDATE",new OrderedIndexProbe(0,probe.query(),probe.options()).review(history).reasonCode());
        }
        var conflict=probe.review(List.of(create,"CREATE TABLE prev(a INT)","RENAME TABLE t TO prev"));
        assertEquals(2,conflict.stoppedAt());
        assertTrue(conflict.candidates().isEmpty());
        assertEquals(1,probe.review(List.of(create,"DROP TABLE other","CREATE TABLE other(a INT)")).stoppedAt());
        for(String bad:List.of("DROP TABLE t,prev","DROP TABLE IF EXISTS t","DROP TABLE t; DELETE FROM t"))
            assertThrows(OrderedDdlReview.UnsupportedStatement.class,()->probe.review(List.of(create,bad,create)));
    }
}
