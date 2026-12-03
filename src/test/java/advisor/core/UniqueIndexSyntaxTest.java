package advisor.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UniqueIndexSyntaxTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    @Test void reviewAliasWithoutChangingOriginalOrOffsets(){
        String sql="CREATE TABLE t(a int COMMENT '🐱 UNIQUE INDEX', b int, UNIQUE /* one */ INDEX bad(a), UNIQUE INDEX uk_b(b)) COMMENT='unchanged'";
        var result=sdk.reviewMutationSql(sql);
        assertFalse(result.stream().anyMatch(f->"KEY.002".equals(f.code())));
        var bad=result.stream().filter(f->"STA.003".equals(f.code())).toList();
        assertEquals(1,bad.size());assertTrue(bad.getFirst().message().contains("bad"));
        for(var f:result)for(var e:f.evidence())assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));
    }
    @Test void nonConstraintOccurrencesDoNotProveUniqueness(){
        assertTrue(sdk.reviewMutationSql("CREATE TABLE t(a int COMMENT 'UNIQUE INDEX fake(a)')").stream().anyMatch(f->"KEY.002".equals(f.code())));
    }
    @Test void doNotSalvageMalformedOrMultipleStatements(){
        assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql("CREATE TABLE t(a int, UNIQUE INDEX uk(a)); DELETE FROM t"));
        assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql("CREATE TABLE t(a int, UNIQUE INDEX uk(a)"));
    }
    @Test void neverExpandsOnlinePermissions(){
        assertThrows(IllegalArgumentException.class,()->sdk.explain(null,"CREATE TABLE t(a int, UNIQUE INDEX uk(a))"));
    }
}
