package advisor.core;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class FileTransferReviewTest {
    private final MysqlAdvisor sdk=new MysqlAdvisor();

    @ParameterizedTest @ValueSource(strings={
        "LOAD DATA INFILE 'data.txt' INTO TABLE db2.my_table;",
        "LOAD    DATA INFILE 'data.txt' INTO TABLE db2.my_table;",
        "LOAD /* private comment */ DATA INFILE 'data.txt' INTO TABLE db2.my_table;",
        "LOAD DATA LOW_PRIORITY LOCAL infile 'private;file' IGNORE INTO TABLE `日表` PARTITION(p1,p2) CHARACTER SET utf8mb4 COLUMNS TERMINATED BY ',' LINES TERMINATED BY 'x' IGNORE 1 ROWS (id,@tmp) SET val=trim(@tmp)",
        "LOAD DATA CONCURRENT INFILE 'private' REPLACE INTO TABLE t",
        "SELECT a,b,a+b INTO OUTFILE '/tmp/result.txt' FIELDS TERMINATED BY ',' OPTIONALLY ENCLOSED BY '\"' LINES TERMINATED BY '\\n' FROM test_table;",
        "SELECT '😀' FROM t INTO /* private */ dumpfile 'private;file'",
        "SELECT a FROM t INTO OUTFILE 'private' FOR UPDATE",
        "WITH q AS (SELECT 1 AS x) SELECT x FROM q INTO OUTFILE 'private' CHARACTER SET utf8mb4",
        "SELECT 1 UNION ALL SELECT 2 INTO OUTFILE 'private'"})
    void detectsSourceKeywordOnly(String sql){
        var findings=review(sql);
        assertEquals(1,findings.size());var h=findings.getFirst();assertEquals("RES.008",h.code());
        var e=h.evidence().getFirst();String word=sql.substring(e.span().start(),e.span().end());
        assertEquals(word,e.value());assertTrue(word.matches("(?i)INFILE|OUTFILE|DUMPFILE"));
        assertFalse(h.toString().contains("private"));assertFalse(h.toString().contains("data.txt"));
        assertThrows(IllegalArgumentException.class,()->sdk.analyzeOwned(()->{throw new AssertionError("JDBC");},sql,AnalyzeOptions.DEFAULT));
    }

    @ParameterizedTest @ValueSource(strings={
        "SELECT id, data INTO @x, @y FROM test.t1 LIMIT 1;",
        "SELECT 'LOAD DATA INFILE', 'INTO OUTFILE', 'INTO DUMPFILE' FROM t",
        "SELECT `outfile` FROM `load` /* INTO OUTFILE 'x' */"})
    void notAFileOperation(String sql){assertTrue(review(sql).stream().noneMatch(f->f.code().equals("RES.008")));}

    @Test void variableTargetDoesNotSuppressNormalReview(){
        var hits=review("SELECT * INTO @result FROM t");
        assertTrue(hits.stream().anyMatch(f->f.code().equals("COL.001")));
    }
    @ParameterizedTest @ValueSource(strings={
        "LOAD DATA INFILE path INTO TABLE t","LOAD DATA INFILE 'x' INTO TABLE",
        "LOAD DATA INFILE 'x' INTO TABLE t; DROP TABLE t","LOAD DATA LOCAL INFILE 'x' TABLE t",
        "LOAD DATA INFILE 'x' INTO TABLE t SET a=1 WHERE id=1",
        "SELECT 1 INTO OUTFILE 'x'; SELECT 2","SELECT 1 INTO OUTFILE",
        "SELECT 1 INTO DUMPFILE 'x' FIELDS TERMINATED BY ','",
        "SELECT 1 INTO OUTFILE 'x' INTO OUTFILE 'y'",
        "SELECT 1 INTO OUTFILE 'x' FROM t UNION ALL SELECT 2",
        "SELECT (SELECT 1 INTO OUTFILE 'x')","SELECT 1 INTO OUTFILE 'x' /*!80000 FROM t */",
        "SELECT a FROM t WHERE INTO OUTFILE 'x' id=1"})
    void rejectsInvalidOrAmbiguousBoundary(String sql){assertThrows(IllegalArgumentException.class,()->review(sql));}

    private List<Finding> review(String sql){return sql.startsWith("LOAD")?sdk.reviewMutationSql(sql):sdk.reviewSql(sql);}
}
