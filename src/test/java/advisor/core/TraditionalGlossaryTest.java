package advisor.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TraditionalGlossaryTest {
    final MysqlAdvisor sdk=new MysqlAdvisor();
    final String header="select_type\ttable\ttype\tExtra\n";
    @Test void explainsDistinctTermsOnceAndKeepsAllSourceRows(){
        var r=sdk.inspectTraditionalPlan(header+"PRIMARY\ta\tALL\tUsing filesort; Using temporary; Using filesort\n"+
                "DEPENDENT SUBQUERY\tb\tref\tUsing filesort; Using index condition");
        var notes=r.explanations();
        var filesort=notes.stream().filter(n->n.term().equals("Using filesort")).findFirst().orElseThrow();
        assertEquals("extra",filesort.field());assertTrue(filesort.highlighted());assertTrue(filesort.meaning().contains("磁盘"));
        assertEquals(List.of("rows[0]","rows[1]"),filesort.paths());
        assertEquals(1,notes.stream().filter(n->n.term().equals("Using filesort")).count());
        assertEquals(List.of("ACCESS_TYPE"),r.findings().stream().map(Finding::code).toList(),"glossary is not a rule hit");
        assertTrue(notes.stream().anyMatch(n->n.term().equals("ALL") && n.highlighted()));
        assertTrue(notes.stream().anyMatch(n->n.term().equals("DEPENDENT SUBQUERY")));
    }
    @Test void exactMarkersBeatOverlappingPrefixesAndPayloads(){
        String extra="Using index for group-by (scanning); Using where with pushed condition; Impossible WHERE noticed after reading const tables; "+
                "FirstMatch(`a;Using filesort;b`); Using union(ix_a,ix_b); Unknown text Using temporary; Using index conditionally";
        var r=sdk.inspectTraditionalPlan(header+"UNKNOWN\tt\tunknown\t"+extra);
        assertEquals(List.of("Using index for group-by","Using where with pushed condition","Impossible WHERE noticed after reading const tables","FirstMatch","Using union"),
                r.explanations().stream().map(TraditionalPlan.Explanation::term).toList());
        assertEquals(extra,r.rows().getFirst().get("extra"));
    }
    @Test void independentHighlightsDoNotChangeMeanings(){
        var options=new TraditionalPlan.Options(Set.of("SIMPLE"),Set.of("ref"),0,0,Set.of("Using join buffer"));
        var r=sdk.inspectTraditionalPlan(header+"SIMPLE\tt\tref\tUsing join buffer (hash join); Using filesort; Impossible WHERE",options);
        assertEquals(List.of("SIMPLE","ref","Using join buffer"),r.explanations().stream().filter(TraditionalPlan.Explanation::highlighted).map(TraditionalPlan.Explanation::term).toList());
        var where=r.explanations().getLast();assertEquals("Impossible WHERE",where.term());assertTrue(where.meaning().contains("不可能"));
    }
    @Test void jsonAccessModesReuseGlossaryWithoutInventingSelectTypeOrExtra(){
        var json="""
          {"query_block":{"nested_loop":[{"table":{"table_name":"t","access_type":"ALL"}},
          {"table":{"table_name":"t","access_type":"ref"}},{"table":{"table_name":"u","access_type":"ALL"}},
          {"table":{"table_name":"v","access_type":"unrecognized"}},{"table":{"table_name":"w"}}]}}
          """;
        var plan=sdk.parseExplain(json);
        var terms=plan.explainAccessTypes(Set.of("ref"));
        assertEquals(List.of("ALL","ref"),terms.stream().map(TraditionalPlan.Explanation::term).toList());
        assertEquals(List.of("root/nested_loop[0]/table","root/nested_loop[2]/table"),terms.getFirst().paths());
        assertEquals("access_type",terms.getFirst().field());
        assertFalse(terms.getFirst().highlighted());assertTrue(terms.getLast().highlighted());
        assertTrue(plan.explainAccessTypes().getFirst().highlighted());
        var traditional=sdk.inspectTraditionalPlan(header+"SIMPLE\tt\tref\tNULL");
        assertEquals(traditional.explanations().stream().filter(e->e.field().equals("type")).findFirst().orElseThrow().meaning(),
                terms.getLast().meaning());
    }
}
