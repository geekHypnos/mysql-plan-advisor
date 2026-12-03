package advisor.core;

import java.util.List;
import java.util.stream.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class OfflinePredicateReviewTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "x IN (1,NULL)|ARG.004|true","x NOT IN (NULL)|ARG.004|true","x IN ('NULL')|ARG.004|false",
        "x IN (SELECT NULL FROM b)|ARG.004|false","x IS NOT NULL|ARG.006|true","x='IS NULL'|ARG.006|false",
        "x NOT IN (1,2)|ARG.011|true","x NOT LIKE 'a%'|ARG.011|true","x IN (1,2)|ARG.011|false",
        "x LIKE '%abc'|ARG.001|true","x LIKE '!%abc' ESCAPE '!'|ARG.001|false",
        "x LIKE '!%abc' ESCAPE '!'|ARG.002|true","x LIKE 'abc'|ARG.002|true","x LIKE 'a_c'|ARG.002|false",
        "x LIKE '!%_abc' ESCAPE '!'|ARG.002|false","x LIKE ?|ARG.002|false",
        "x REGEXP '^a.*'|ARG.007|true","x REGEXP '^a.*'|ARG.002|false","x='regexp'|ARG.007|false",
        "x=' abc'|ARG.009|true","x='abc '|ARG.009|true","x='a b'|ARG.009|false"})
    void literalAndPredicateCases(String predicate,String rule,boolean expected){
        check("SELECT x FROM a WHERE "+predicate,rule,expected);
    }
    void check(String sql,String rule,boolean expected){
        var found=sdk.reviewSql(sql).stream().filter(f->f.code().equals(rule)).toList();
        assertEquals(expected,!found.isEmpty(),sql);
        for(var f:found){var e=f.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));}
    }
    @Test void threshold(){
        for(int n:List.of(10,11)){
            String items=IntStream.range(0,n).mapToObj(Integer::toString).collect(Collectors.joining(","));
            check("SELECT x FROM a WHERE x IN ("+items+")","ARG.005",n==11);
            check("SELECT x FROM a WHERE x NOT IN ("+items+")","ARG.005",false);
        }
    }
    @Test void queryShape(){
        check("SELECT x FROM a LIMIT 1","RES.002",true);check("SELECT x FROM a ORDER BY x LIMIT 1","RES.002",false);
        check("SELECT sysdate()","FUN.004",true);check("SELECT 'sysdate()'","FUN.004",false);
        check("SELECT count(x) FROM a","FUN.005",true);check("SELECT count(*) FROM a","FUN.005",false);
        check("SELECT x FROM a UNION SELECT x FROM b","SUB.002",true);check("SELECT x FROM a UNION ALL SELECT x FROM b","SUB.002",false);
    }
}
