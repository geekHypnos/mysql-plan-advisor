package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TraditionalPlanTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final String header="select_type\ttable\ttype\tref\trows\tfiltered\tExtra";
    @Test void typedFieldsThresholdsAndMultirowFirstRowException(){
        var r=sdk.inspectTraditionalPlan(header+"\r\nPRIMARY\ta\tALL\tNULL\t9999\t100.00\tUsing where\r\nDEPENDENT SUBQUERY\tb\tref\tNULL\t10000\t100\t\r\n");
        assertEquals(2,r.rows().size());
        assertEquals(List.of("ACCESS_TYPE","NO_REF","ESTIMATED_ROWS","HIGH_FILTERED"),r.findings().stream().map(Finding::code).toList());
        var e=r.findings().get(2).evidence().getFirst();assertEquals("rows[1]",e.path());
        assertEquals(10000L,e.value());assertEquals("rows/scan",e.unit());
        assertEquals(100d,r.findings().getLast().evidence().getFirst().value());
    }
    @Test void asciiOutputAndExplicitNullVersusMissing(){
        var ascii="+-------------+-------+-------+------+\n| select_type | table | type  | ref  |\n+-------------+-------+-------+------+\n| SIMPLE      | t     | const | NULL |\n+-------------+-------+-------+------+\n1 row in set (0.00 sec)";
        assertEquals(List.of("NO_REF"),sdk.inspectTraditionalPlan(ascii).findings().stream().map(Finding::code).toList());
        assertTrue(sdk.inspectTraditionalPlan("table\ttype\tselect_type\nt\tconst\tSIMPLE").findings().isEmpty());
    }
    @Test void configurableRulesAndDisabledThresholds(){
        String text=header+"\nDEPENDENT SUBQUERY\tt\tref\ta.id\t9\t80.00\tUsing index";
        var opts=new TraditionalPlan.Options(Set.of("DEPENDENT SUBQUERY"),Set.of("ref"),9,80);
        assertEquals(List.of("SELECT_TYPE","ACCESS_TYPE","ESTIMATED_ROWS","HIGH_FILTERED"),
            sdk.inspectTraditionalPlan(text,opts).findings().stream().map(Finding::code).toList());
        assertTrue(sdk.inspectTraditionalPlan(text,new TraditionalPlan.Options(Set.of(),Set.of(),0,0)).findings().isEmpty());
        assertThrows(IllegalArgumentException.class,()->new TraditionalPlan.Options(Set.of(),Set.of(),0,Double.NaN));
    }
    @Test void emptyWarningTermsDoNotMatchMissingPlanCells(){
        var opts=new TraditionalPlan.Options(Set.of("","PRIMARY"),Set.of("","ALL"),0,0);
        var plan=sdk.inspectTraditionalPlan(header+"\n\tt0\t\tconst\t0\t0\t",opts);
        assertTrue(plan.findings().isEmpty());
        assertEquals(List.of("SELECT_TYPE","ACCESS_TYPE"),sdk.inspectTraditionalPlan(
                header+"\nPRIMARY\tt1\tALL\tconst\t0\t0\t",opts).findings().stream().map(Finding::code).toList());
    }
    @Test void nullTableAndNoTablesUsedAreStillEvidence(){
        var report=sdk.inspectTraditionalPlan(header+"\nSIMPLE\tNULL\tNULL\tNULL\tNULL\tNULL\tNo tables used");
        assertEquals("No tables used",report.rows().getFirst().get("extra"));
        assertEquals(List.of("NO_REF"),report.findings().stream().map(Finding::code).toList());
        assertThrows(UnsupportedOperationException.class,()->report.rows().getFirst().put("rows","0"));
    }
    @Test void malformedInputIsNotAnEmptyHealthyReport(){
        for(String text:List.of("",header,header+"\nSIMPLE\tt",header+"\nSIMPLE\tt\tref\ta\t-2\t50\t",header+"\nSIMPLE\tt\tref\ta\t2\t101\t",header+"\nSIMPLE\tt\tref\ta\t2\tNaN\t","table\ttype\tTYPE\tselect_type\nt\tALL\tALL\tSIMPLE"))
            assertThrows(IllegalArgumentException.class,()->sdk.inspectTraditionalPlan(text));
    }
    private static final String FIRST="*************************** 1. row ***************************\n"+
            "  select_type: SIMPLE\n        table: t\n         type: ALL\n        Extra: Using where: condition\n";
    private static final String SECOND="*************************** 2. row ***************************\n"+
            "table: u\nselect_type: SIMPLE\ntype: ref\nExtra: NULL";
    @Test void verticalRowsUseTheSameEvidenceAndRulesAsBatchRows(){
        var vertical=sdk.inspectTraditionalPlan(FIRST+SECOND+"\n2 rows in set, 1 warning (0.00 sec)\n");
        var batch=sdk.inspectTraditionalPlan("select_type\ttable\ttype\tExtra\nSIMPLE\tt\tALL\tUsing where: condition\nSIMPLE\tu\tref\tNULL");
        assertEquals(batch,vertical);
    }
    @Test void verticalInputCannotSilentlyCarryOverOrLoseCells(){
        for(String text:List.of(FIRST+SECOND.replace("2. row","3. row"),FIRST+SECOND.replace("type: ref\n",""),
                FIRST+SECOND+"\nTYPE: ALL",FIRST+SECOND+"\n1 row in set",FIRST+SECOND.substring(0,SECOND.indexOf('\n'))))
            assertThrows(IllegalArgumentException.class,()->sdk.inspectTraditionalPlan(text));
    }
    @Test void jsonAccessScreeningKeepsTypedPathsAndSkipsOnlyLeadingRefAndFiltered(){
        var plan=sdk.parseExplain("""
          {"query_block":{"nested_loop":[
           {"table":{"table_name":"t","access_type":"ALL","rows_examined_per_scan":9,"filtered":"80.00"}},
           {"table":{"table_name":"t","access_type":"ref","rows_examined_per_scan":8,"filtered":80}},
           {"table":{"table_name":"u","ref":["const"]}}]}}
          """);
        var matches=plan.reviewTableAccesses(new TraditionalPlan.Options(Set.of("SIMPLE"),Set.of("ALL"),9,80));
        assertEquals(List.of("ACCESS_TYPE","ESTIMATED_ROWS","NO_REF","HIGH_FILTERED"),matches.stream().map(Finding::code).toList());
        assertEquals(Evidence.plan("root/nested_loop[1]/table","table_name","t","name"),matches.get(2).evidence().getFirst());
        assertEquals(Evidence.plan("root/nested_loop[1]/table","filtered",80d,"percent"),matches.getLast().evidence().getFirst());
        var disabled=new TraditionalPlan.Options(Set.of("SIMPLE"),Set.of(),0,0);
        assertEquals(List.of("NO_REF"),plan.reviewTableAccesses(disabled).stream().map(Finding::code).toList());
        assertTrue(sdk.parseExplain("{\"query_block\":{\"message\":\"No tables used\"}}").reviewTableAccesses(disabled).isEmpty());
    }

    @Test void filteredDoesNotRoundUpOrAcceptJavaLiterals(){
        String input=header+"\nSIMPLE\tt\tref\ta.id\t9\t";
        var opts=new TraditionalPlan.Options(Set.of(),Set.of(),0,80);
        assertTrue(sdk.inspectTraditionalPlan(input+"79.999999999999999\t",opts).findings().isEmpty());
        for(String invalid:List.of("100.000000000000001","80d","0x1.4p6"))
            assertThrows(IllegalArgumentException.class,()->sdk.inspectTraditionalPlan(input+invalid+"\t",opts));
    }
}
