package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.Set;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

class MutationReviewTest {
    private final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @CsvSource(delimiter='|',value={
        "UPDATE t SET v=1|CLA.015","UPDATE t SET v=1 WHERE id=1|none",
        "DELETE FROM t|CLA.014 SEC.003","DELETE FROM t WHERE id=1|SEC.003",
        "UPDATE t SET v=2 WHERE id>0 ORDER BY id LIMIT 5|RES.003 RES.004",
        "INSERT INTO t VALUES (1)|COL.002","INSERT INTO t(id) VALUES (1)|none",
        "INSERT INTO t(id) SELECT id FROM s|LCK.001 CLA.001",
        "INSERT INTO t(id) VALUES (1) ON DUPLICATE KEY UPDATE id=2|LCK.002",
        "TRUNCATE TABLE t|SEC.001 SEC.003"})
    void returnsOnlyApplicableFindings(String sql,String expected){
        var hits=sdk.reviewMutationSql(sql);
        assertEquals(expected.equals("none")?Set.of():Set.of(expected.split(" ")),
            hits.stream().map(Finding::code).collect(Collectors.toSet()));
        for(var hit:hits){
            var e=hit.evidence().getFirst();
            assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
        }
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,sql));
        assertThrows(IllegalArgumentException.class,()->sdk.explainAnalyze(()->{throw new AssertionError("opened connection");},sql,VerifyOptions.DEFAULT));
    }
    @Test void thresholdCountsRowsNotColumnsAndIncludesReplace(){
        for(String verb:java.util.List.of("INSERT","REPLACE")){
            String prefix=verb+" INTO t(id) VALUES ";
            for(int n:new int[]{100,101})
                assertEquals(n>100,sdk.reviewMutationSql(prefix+String.join(",",java.util.Collections.nCopies(n,"(1)")))
                    .stream().anyMatch(f->f.code().equals("ARG.012")));
            assertFalse(sdk.reviewMutationSql(verb+" INTO t VALUES ("+String.join(",",java.util.Collections.nCopies(101,"1"))+")")
                .stream().anyMatch(f->f.code().equals("ARG.012")));
        }
    }
    @Test void singleSupportedStatementOnly(){
        for(String sql:new String[]{"DELETE FROM t; UPDATE t SET x=2","SELECT 1","CREATE DATABASE sandbox_db ENCRYPTION='Y'",""})
            assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql(sql));
    }
}
