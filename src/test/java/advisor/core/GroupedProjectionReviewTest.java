package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class GroupedProjectionReviewTest {
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "select c1,c2,c3 from t1 where c2='foo' group by c2|c1",
        "select col,col2,sum(col1) from tb group by col|col2",
        "select col,col1 from tb group by col,sum(col1)|col1",
        "select * from tb group by col|*","select tb.* from tb group by col|tb.*",
        "select id from film|-","select col,sum(col1) from tb group by col|-",
        "select count(*) as cnt,language_id from film group by language_id|-",
        "select count(*) as cnt from film group by language_id|-",
        "select a.id,b.id from t a join u b on a.k=b.k group by a.id|b.id",
        "select a.id from t a join u b using(id) group by id|-",
        "select t.a,sum(b) from t group by a|-","select a,sum(b) from t group by t.a|-",
        "select t.a as k, lower(t.a) from t group by k|-","select t.a as k,b from t group by k|b",
        "select a,b,count(*) from t group by 2|a","select a+1,count(*) from t group by 1|-",
        "select lower(a),count(*) from t group by lower(a)|-",
        "select LOWER(a) from t group by lower(t.a)|-",
        "select x.a+1 from t x group by a+1|-",
        "select concat(a,'A') from t group by concat(a,'a')|a","select a,count(*) from t group by lower(a)|a",
        "select a+sum(b) from t group by c|a","select lower(b) from t group by c|b",
        "select a+b from t group by a,b|-","select lower(a),42 from t group by a|-",
        "select b,count(*) from t where b='a' and c>1 group by a|-",
        "select b,count(*) from t where b='a' or c>1 group by a|b",
        "select a,(select max(b) from s) from t group by a|-",
        "select (select d from s group by e) from t group by a|d",
        "select a as k,b as k from t group by k|-",
        "create view v as select a,b from t group by a|b"})
    void auditInTheOwningQueryBlock(String sql,String expected){
        var sdk=new MysqlAdvisor();
        var result=sql.startsWith("create")?sdk.reviewMutationSql(sql):sdk.reviewSql(sql);
        var hits=result.stream().filter(f->f.code().equals("RES.001")).toList();
        if(expected.equals("-")){assertTrue(hits.isEmpty());return;}
        assertEquals(1,hits.size());
        var hit=hits.getFirst();var e=hit.evidence().getFirst();
        assertEquals(expected,e.value());assertEquals(expected,sql.substring(e.span().start(),e.span().end()));
        assertTrue(hit.recommendation().contains("函数依赖"));
    }
}
