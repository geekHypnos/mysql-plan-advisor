package advisor.core;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class StatementTypeAuditTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    void check(String sql,String rule,boolean yes){
        var hits=sdk.reviewMutationSql(sql).stream().filter(f->f.code().equals(rule)).toList();
        assertEquals(yes,!hits.isEmpty(),sql);
        for(var h:hits){var e=h.evidence().getFirst();assertEquals(e.value(),sql.substring(e.span().start(),e.span().end()));}
    }
    @Test void ddlIdentifierIsTheTargetNotAnUnrelatedObject(){
        for(String template:new String[]{"ALTER VIEW %s AS SELECT 1","ANALYZE TABLE %s","DROP INDEX ix ON %s"}){
            check(template.formatted("dual"),"TBL.003",true);
            check(template.formatted("events"),"TBL.003",false);
        }
        check("DROP INDEX dual ON events","TBL.003",false);
        assertThrows(IllegalArgumentException.class,()->sdk.reviewMutationSql("ANALYZE TABLE dual; SELECT 1"));
    }
    @Test void clockFunctionInSetValuesNotFunctionNameInLiteral(){
        for(String verb:new String[]{"INSERT","REPLACE"}){
            check(verb+" INTO t SET a=SYSDATE()","FUN.004",true);
            check(verb+" INTO t SET a='SYSDATE()'","FUN.004",false);
        }
    }
}
