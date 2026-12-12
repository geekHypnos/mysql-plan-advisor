package advisor.core;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DdlOptionParityTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @ParameterizedTest @CsvSource(delimiter='|',quoteCharacter='~',value={
        "ALTER TABLE t ENGINE=MyISAM|TBL.002|true","ALTER TABLE t ENGINE=innodb|TBL.002|false",
        "ALTER TABLE t CONVERT TO CHARACTER SET latin1|TBL.005|true","ALTER TABLE t DEFAULT CHARACTER SET utf8mb4|TBL.005|false",
        "ALTER TABLE t DEFAULT CHARSET=latin1|TBL.005|true","ALTER TABLE t CHARSET=utf8mb4 COLLATE utf8mb4_bin|TBL.008|true",
        "ALTER TABLE t ADD note VARCHAR(8) CHARACTER SET latin1|TBL.005|false",
        "ALTER TABLE t ADD INDEX bad (a)|STA.003|true","ALTER TABLE t ADD UNIQUE INDEX bad (a)|STA.003|true",
        "ALTER TABLE t ADD KEY idx_a(a)|STA.003|false","ALTER TABLE t ADD UNIQUE KEY uk_a(a)|STA.003|false",
        "ALTER TABLE t ADD PRIMARY KEY(a)|STA.003|false",
        "CREATE DATABASE db /*!40100 DEFAULT CHARACTER SET latin1 */;|TBL.005|true",
        "CREATE SCHEMA IF NOT EXISTS db DEFAULT CHARSET=utf8mb4|TBL.005|false",
        "CREATE DATABASE db /*!40100 DEFAULT COLLATE latin1_bin */;|TBL.008|true",
        "CREATE TABLE t(id int) DEFAULT COLLATE=latin1_bin|TBL.008|true",
        "ALTER TABLE t DEFAULT COLLATE=utf8mb4_bin|TBL.008|true",
        "CREATE TABLE t(c VARCHAR(8) COLLATE latin1_bin)|TBL.008|false","CREATE DATABASE db|TBL.008|false",
        "CREATE TABLE t(c int COMMENT 'DEFAULT COLLATE latin1_bin')|TBL.008|false"})
    void scopes(String sql,String code,boolean expected){
        var hits=sdk.reviewMutationSql(sql).stream().filter(f->code.equals(f.code())).toList();
        assertEquals(expected?1:0,hits.size());
        for(var f:hits)for(var e:f.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
    }
    @Test void alterEvidenceUsesTheOptionInItsOwnClauseRatherThanTableOrComment(){
        String sql="ALTER TABLE latin1_bin ADD note VARCHAR(8) COMMENT 'COLLATE latin1_bin', DEFAULT COLLATE=latin1_bin";
        var finding=sdk.reviewMutationSql(sql).stream().filter(f->f.code().equals("TBL.008")).findFirst().orElseThrow();
        var span=finding.evidence().getFirst().span();
        assertEquals(sql.lastIndexOf("latin1_bin"),span.start());assertEquals(sql.length(),span.end());
    }
    @Test void matchesPinnedTableCollateCallback() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var rows=java.nio.file.Files.readAllLines(java.nio.file.Path.of("benchmarks/business-sql/parity/direct/table-collate.jsonl"));
        assertFalse(rows.isEmpty());
        for(var row:rows){
            var c=mapper.readTree(row);var sql=c.get("sql").asText();
            var hits=sdk.reviewMutationSql(sql,1024,Set.of(c.get("allowed").asText())).stream()
                    .filter(f->f.code().equals("TBL.008")).toList();
            assertEquals(c.get("code").asText().equals("TBL.008")?1:0,hits.size(),row);
            for(var hit:hits)for(var e:hit.evidence())
                assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()),row);
        }
    }
    @Test void callerPolicyChecksExplicitCollationOnly(){
        var sql="CREATE DATABASE db DEFAULT CHARACTER SET latin1 COLLATE latin1_bin";
        var hits=sdk.reviewMutationSql(sql,1024,Set.of(" LaTiN1_bIn "));
        assertTrue(hits.stream().noneMatch(f->f.code().equals("TBL.008")));
        assertTrue(hits.stream().anyMatch(f->f.code().equals("TBL.005")));
        var conditional=sdk.reviewMutationSql("CREATE DATABASE db /*!99999 DEFAULT COLLATE latin1_bin */").getFirst();
        assertTrue(conditional.message().contains("99999"));assertEquals("latin1_bin",conditional.evidence().getFirst().value());
    }
    @ParameterizedTest @ValueSource(strings={"CREATE DATABASE d /*!40100 DEFAULT COLLATE latin1_bin; DELETE FROM t */",
        "CREATE DATABASE d COLLATE latin1_bin; SELECT 1","CREATE DATABASE d DEFAULT CHARACTER SET",
        "CREATE DATABASE d /*!40100 DEFAULT COLLATE latin1_bin */ unexpected",
        "CREATE DATABASE d COLLATE latin1_bin COLLATE utf8_bin",
        "CREATE DATABASE d COLLATE 'latin1_bin", "CREATE DATABASE d COLLATE 'latin1_bin; SELECT 1'"})
    void unknownOrMultipleClausesAreNotSilentlyAccepted(String sql){
        assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql(sql));
    }
}
