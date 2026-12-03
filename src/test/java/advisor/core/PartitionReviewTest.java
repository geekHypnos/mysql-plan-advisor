package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class PartitionReviewTest {
    private final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "create table trb3(id int, purchased date) PARTITION BY RANGE(YEAR(purchased)) (PARTITION p0 VALUES LESS THAN (1990),PARTITION p1 VALUES LESS THAN (1995))|trb3",
        "create table db.t(a int) engine=innodb partition by hash(a) partitions 4|db.t",
        "create table t(a int) partition by linear key(a) partitions 2|t",
        "alter table t1 add partition (partition p3 values less than (2002))|t1",
        "alter table t reorganize partition p0 into (partition p1 values less than(20), partition p2 values less than(30))|t",
        "alter table t partition by range columns(a) (partition p0 values less than maxvalue)|t",
        "create table t(a int comment 'partition by range') comment='partition by hash(a)'|-",
        "create table t(a int) /* partition by range(a) */|-",
        "alter table t drop partition p1|-","alter table t truncate partition p0|-",
        "alter table t add partition partitions 3|-"})
    void warnsAboutDefinitionsNotAllPartitionOperations(String sql,String target){
        var hits=sdk.reviewMutationSql(sql).stream().filter(f->f.code().equals("TBL.001")).toList();
        if(target.equals("-")){assertTrue(hits.isEmpty());return;}
        assertEquals(1,hits.size());var e=hits.getFirst().evidence().getFirst();
        assertEquals(target,sql.substring(e.span().start(),e.span().end()));
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,sql));
    }
    @Test void fallbackRetainsOtherDiagnosticsAndRejectsExtraStatements(){
        String prefix="CREATE TABLE t(id int,body blob,INDEX(body(10),id)) ENGINE=InnoDB ";
        String suffix="PARTITION BY RANGE(id) (PARTITION p VALUES LESS THAN (100))";
        var codes=sdk.reviewMutationSql(prefix+suffix).stream().map(Finding::code).toList();
        assertTrue(codes.contains("KEY.004"));assertTrue(codes.contains("TBL.001"));assertFalse(codes.contains("TBL.002"));
        assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql(prefix+suffix+"; DROP TABLE t"));
        assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql(prefix+"PARTITION BY RANGE(id) (PARTITION p VALUES LESS THAN ("));
    }
}
