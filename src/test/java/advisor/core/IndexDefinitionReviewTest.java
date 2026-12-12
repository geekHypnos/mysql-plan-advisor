package advisor.core;
import java.util.stream.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class IndexDefinitionReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "create index idx_name on t(last_name,first_name)|KEY.004|true",
        "alter table t add index idx_name(last_name,first_name)|KEY.004|true",
        "create table t(id int,body blob,index(body(10),id))|KEY.004|true",
        "alter table t add primary key(a,b)|KEY.004|true",
        "alter table t add unique key uk_ab(a,b)|KEY.004|true",
        "alter table t add foreign key(a,b) references p(x,y)|KEY.004|true",
        "create fulltext index ix on t(subject,body)|KEY.004|true",
        "create index idx_a on t(a)|KEY.004|false",
        "create table t(a int,b int,key idx_a(a),key idx_b(b))|KEY.004|false",
        "alter table t add primary key(a,b,c,d,e,f)|KEY.006|true",
        "alter table t add primary key(a,b,c,d,e)|KEY.006|false",
        "create table t(a int, foreign key(a) references p(id))|KEY.003|true",
        "create table t(a int comment 'foreign key')|KEY.003|false",
        "create table t(a int,b int,c int,d int,e int,f int, key idx_x(a,b,c,d,e,f))|KEY.006|true",
        "create table t(a int,b int,c int,d int,e int, key idx_x(a,b,c,d,e))|KEY.006|false",
        "create unique index uk_t on t(a)|KEY.009|true","create index idx_t on t(a)|KEY.009|false",
        "create table t(a int, unique key uk_a(a))|KEY.009|false","alter table t add primary key(a)|KEY.009|true",
        "create fulltext index ix on t(body)|KEY.010|true","create table t(a text comment 'FULLTEXT')|KEY.010|false",
        "create table t(a int, unique key(a))|STA.003|true","create table t(a int, key(a))|STA.003|true",
        "create table t(a int unique)|STA.003|false",
        "create table t(a int, key bad(a))|STA.003|true","create table t(a int, key idx_a(a))|STA.003|false",
        "create table t(a int, unique key idx_a(a))|STA.003|true","create table t(a int, primary key(a))|STA.003|false"})
    void check(String sql,String code,boolean expected){
        var hits=new MysqlAdvisor().reviewMutationSql(sql).stream().filter(f->code.equals(f.code())).toList();
        assertEquals(expected,!hits.isEmpty());
        for(var hit:hits){var e=hit.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));}
    }
    @Test void unnamedIndexesDoNotInventNamesOrShiftLaterEvidence(){
        String sql="CREATE TABLE t(a INT COMMENT '🍊', b INT, KEY(a,b), UNIQUE INDEX(b,a), "+
                "KEY _advisor_unnamed(a), ip VARCHAR(20) DEFAULT '192.0.2.3')";
        var report=new MysqlAdvisor().reviewMutationSql(sql);
        assertEquals(2,report.stream().filter(f->f.code().equals("KEY.004")).count());
        var badNames=report.stream().filter(f->f.code().equals("STA.003")).toList();
        assertEquals(3,badNames.size());
        assertEquals(2,badNames.stream().filter(f->f.message().contains("未显式命名")).count());
        assertEquals(1,badNames.stream().filter(f->f.message().contains("_advisor_unnamed")).count());
        var ip=report.stream().filter(f->f.code().equals("LIT.001")).findFirst().orElseThrow().evidence().getFirst();
        assertEquals("192.0.2.3",sql.substring(ip.span().start(),ip.span().end()));
        assertThrows(IllegalArgumentException.class,()->new MysqlAdvisor().reviewMutationSql(sql+"; DELETE FROM t"));
        assertThrows(IllegalArgumentException.class,()->new MysqlAdvisor().reviewMutationSql("create table t(a int,index(,a))"));
    }
    @Test void countThreshold(){
        for(int n:new int[]{10,11}){
            String keys=IntStream.range(0,n).mapToObj(i->"key idx_"+i+"(a)").collect(Collectors.joining(","));
            check("create table t(a int,"+keys+")","KEY.005",n>10);
        }
    }
}
