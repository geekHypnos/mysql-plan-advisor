package advisor.workload;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.workload.WorkloadAuditBoundaryTest.audit;

class DerivedTableAndStreamTest {
    private void hit(String sql,String code,String text){
        var found=audit(sql).findings().stream().filter(f->f.code().equals(code)).findFirst().orElseThrow();
        var s=found.locations().getFirst().span();assertEquals(text,sql.substring(s.start(),s.end()));
    }
    @Test void derivedKeysNeedEvidenceNotInventedMissingPrimaryKeys(){
        hit("CREATE TABLE dst LIKE src","CHECK_INHERITED_ROW_KEY","src");
        hit("CREATE TABLE dst AS SELECT * FROM src","CHECK_CTAS_ROW_KEY","dst");
        for(var q:new String[]{"CREATE TABLE dst (v INT PRIMARY KEY) AS SELECT v FROM src","CREATE TABLE dst (v INT PRIMARY KEY)"})
            assertTrue(audit(q).findings().stream().noneMatch(f->f.code().startsWith("CHECK_")));
    }
    @Test void vschemaChecksTheTargetNotAKeyspaceOrIndexName(){
        hit("ALTER VSCHEMA ADD TABLE app.`dual`","TBL.003","`dual`");
        hit("ALTER VSCHEMA DROP TABLE DUAL","TBL.003","DUAL");
        hit("ALTER VSCHEMA ON dual DROP VINDEX ix","TBL.003","dual");
        for(var q:new String[]{"ALTER VSCHEMA ADD TABLE dual.events","ALTER VSCHEMA ON t DROP VINDEX dual",
                "ALTER VSCHEMA ADD TABLE t /* dual */","ALTER VSCHEMA ADD TABLE dual; SELECT 1",
                "ALTER VSCHEMA ADD TABLE `Dual`"})
            assertTrue(audit(q).findings().stream().noneMatch(f->f.code().equals("TBL.003")),q);
    }
    @Test void lexicalNamingDoesNotUseValuesOrCommentsAsIdentifiers(){
        hit("ADMIN CHECK TABLE tenant__events","STA.004","tenant__events");
        hit("OPTIMIZE TABLE `租户`","KWR.004","`租户`");
        for(var q:new String[]{"EXECUTE stmt_old /* tenant__events */","CALL p('do__not__rename')",
                "ADMIN CHECK TABLE tenant_events","ADMIN CHECK TABLE tenant /* `租户` */"})
            assertTrue(audit(q).findings().stream().noneMatch(f->f.code().equals("STA.004")||f.code().equals("KWR.004")),q);
    }
    @Test void terminalPolicyNamesItsScopeAndRejectsUnprovenForms(){
        for(var q:new String[]{"BEGIN","START TRANSACTION WITH CONSISTENT SNAPSHOT","COMMIT;",
                "ROLLBACK","UNLOCK TABLES","KILL TIDB QUERY 18446744073709551615"})
            assertEquals("CONTROL_POLICY_CHECKED",audit(q).diagnosis().reasonCode(),q);
        for(var q:new String[]{"KILL QUERY 18446744073709551616","KILL ?","ROLLBACK TO SAVEPOINT s",
                "BEGIN; SELECT 1","COMMIT /* ! */ AND CHAIN"})
            assertNotEquals("CONTROL_POLICY_CHECKED",audit(q).diagnosis().reasonCode(),q);
    }
    @Test void vitessStreamProjectionIsOfflineOnly(){
        hit("STREAM /* comment */ * FROM t","COL.001","*");
        for(var q:new String[]{"STREAM a FROM t","STREAM '*' FROM t","STREAM * FROM t; SELECT 1","STREAM 1 * 2 FROM t"})
            assertTrue(audit(q).findings().stream().noneMatch(f->f.code().equals("COL.001")),q);
    }
}
