package advisor.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class JsonPlanParserTest {
    @Test void joinTreeRetainsPathsAndTypedMetrics() throws Exception {
        String json;
        try(var in=getClass().getResourceAsStream("/fixtures/join-sort.json")){
            json=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        var root=JsonPlanParser.parse(json).root();
        assertEquals("root",root.path());
        var sort=root.children().getFirst();
        var temp=sort.children().getFirst();
        assertEquals(true,sort.usingFilesort().orElseThrow());
        assertEquals(true,temp.usingTemporaryTable().orElseThrow());
        var loop=temp.children().getFirst();
        assertEquals(ExplainPlan.Operator.NESTED_LOOP,loop.operator());
        var a=loop.children().getFirst(); var b=loop.children().getLast();
        assertEquals("root/ordering_operation/duplicates_removal/nested_loop[0]/table",a.path());
        assertTrue(b.path().endsWith("nested_loop[1]/table"));
        assertEquals(List.of("ix"),a.possibleKeys()); assertTrue(a.chosenKey().isEmpty());
        assertEquals("ix",b.chosenKey().orElseThrow());
        assertEquals(10.5,a.filteredPercent().orElseThrow()); assertTrue(b.filteredPercent().isEmpty());
        assertEquals(0L,b.estimatedRows().orElseThrow());
        assertTrue(a.evidence().contains(Evidence.plan(a.path(),"rows_examined_per_scan",1000L,"rows")));
    }
    @Test void documentedRangeScan() throws Exception {
        try(var in=getClass().getResourceAsStream("/fixtures/world-country.json")){
            var table=JsonPlanParser.parse(new String(in.readAllBytes(),StandardCharsets.UTF_8)).root().children().getFirst();
            assertEquals("root/table",table.path());
            assertEquals("range",table.accessType().orElseThrow());
            assertEquals(17L,table.estimatedRows().orElseThrow());
            assertEquals(100d,table.filteredPercent().orElseThrow());
        }
    }
    @Test void materializedBlockHasItsOwnPaths(){
        var json="""
            {"query_block":{"table":{"table_name":"d","materialized_from_subquery":{
              "using_temporary_table":true,"query_block":{"table":{"table_name":"src"}}}}}}
            """;
        var table=JsonPlanParser.parse(json).root().children().getFirst();
        var materialized=table.children().getFirst();
        assertEquals(true,materialized.usingTemporaryTable().orElseThrow());
        assertEquals("root/table/materialized_from_subquery/query_block/table",
            materialized.children().getFirst().children().getFirst().path());
    }
    @Test void flatAccessViewKeepsSeparateOccurrencesAndOnlyReportedCells(){
        String json="""
          {"query_block":{"nested_loop":[
            {"table":{"table_name":"x","ref":["const","db.t.id"],"key_length":"4,8","partitions":["p0","p1"]}},
            {"table":{"table_name":"x","materialized_from_subquery":{"query_block":{"table":{"table_name":"src"}}}}}
          ]}}
          """;
        var rows=new MysqlAdvisor().parseExplain(json).tableAccesses();
        assertEquals(List.of("x","x","src"),rows.stream().map(n->n.table().orElseThrow()).toList());
        assertEquals(List.of("root/nested_loop[0]/table","root/nested_loop[1]/table",
                "root/nested_loop[1]/table/materialized_from_subquery/query_block/table"),rows.stream().map(ExplainPlan.Node::path).toList());
        var first=rows.getFirst();
        assertEquals("4,8",first.keyLength().orElseThrow());assertEquals(List.of("p0","p1"),first.partitions());
        assertEquals(List.of("const","db.t.id"),first.refs());
        assertTrue(first.evidence().contains(Evidence.plan(first.path(),"ref","db.t.id","text")));
        assertTrue(rows.getLast().keyLength().isEmpty());assertTrue(rows.getLast().refs().isEmpty());
        assertTrue(JsonPlanParser.parse("{\"query_block\":{\"message\":\"No tables used\"}}").tableAccesses().isEmpty());
    }
    @Test void malformedLookupReferenceReportsItsLocation(){
        var ex=assertThrows(IllegalArgumentException.class,()->JsonPlanParser.parse(
                "{\"query_block\":{\"table\":{\"table_name\":\"x\",\"ref\":[\"const\",{}]}}}"));
        assertTrue(ex.getMessage().contains("root/table/ref[1]"));
    }
    @Test void missingAndUnknownFieldsDoNotCreateMetrics(){
        var n=JsonPlanParser.parse("{\"query_block\":{\"table\":{\"table_name\":\"t\",\"extra\":{\"table\":{}}}}}").root().children().getFirst();
        assertTrue(n.estimatedRows().isEmpty()); assertTrue(n.children().isEmpty());
        assertEquals(List.of(Evidence.plan("root/table","table_name","t","name")),n.evidence());
    }
    @ParameterizedTest @ValueSource(strings={"group_by_subqueries","order_by_subqueries","having_subqueries",
            "optimized_away_subqueries","update_value_subqueries"})
    void subqueryListsKeepTheirOwnEvidenceAndCannotBePairedAsSingleTables(String key){
        var inner="{\"query_block\":{\"table\":{\"table_name\":\"s\",\"access_type\":\"ALL\"}}}";
        String parent=switch(key){
            case "group_by_subqueries" -> "grouping_operation";
            case "order_by_subqueries" -> "ordering_operation";
            default -> "";
        };
        String content="{\"table\":{\"table_name\":\"t\"},\""+key+"\":["+inner+","+inner+"]}";
        String json="{\"query_block\":"+(parent.isEmpty()?content:"{\""+parent+"\":"+content+"}")+"}";
        var root=JsonPlanParser.parse(json).root();
        var list=(parent.isEmpty()?root:root.children().getFirst()).children().getLast();
        assertEquals(2,list.children().size());
        String path="root/"+(parent.isEmpty()?"":parent+"/")+key+"[1]/query_block/table";
        assertTrue(list.children().getLast().children().getFirst().evidence().contains(Evidence.plan(path,"access_type","ALL","enum")));
        assertEquals(PlanComparison.Mode.SIDE_BY_SIDE,PlanComparator.compare(json,json).mode());
        assertThrows(IllegalArgumentException.class,()->JsonPlanParser.parse(json.replace("["+inner+","+inner+"]","{}")));
    }
    @Test void bufferedResultIsAnOperatorNotAnInferredSingleTableMatch(){
        String json="{\"query_block\":{\"buffer_result\":{\"using_temporary_table\":true,\"table\":{\"table_name\":\"t\"}}}}";
        var buffer=JsonPlanParser.parse(json).root().children().getFirst();
        assertEquals(ExplainPlan.Operator.BUFFER_RESULT,buffer.operator());
        assertTrue(buffer.usingTemporaryTable().orElseThrow());
        assertEquals("root/buffer_result/table",buffer.children().getFirst().path());
        assertEquals(PlanComparison.Mode.SIDE_BY_SIDE,PlanComparator.compare(json,json).mode());
    }
    @ParameterizedTest @ValueSource(strings={"{","{}", "[]","{\"query_block\":{}}","{\"query_block\":{\"unknown\":1}}","{\"query_block\":{\"nested_loop\":{}}}","{\"query_block\":{\"table\":{\"table_name\":\"a\",\"filtered\":\"abc\"}}}","{\"query_block\":{\"message\":\"No tables used\"}} {}"})
    void rejectsInvalidOrUnsupported(String json){assertThrows(IllegalArgumentException.class,()->JsonPlanParser.parse(json));}

    @Test void filteredRejectsOutOfBoundsBeforeRoundingAndJavaOnlySyntax(){
        for(String bad:java.util.List.of("100.000000000000001","80d","0x1.4p6")){
            String json="{\"query_block\":{\"table\":{\"table_name\":\"t\",\"filtered\":\""+bad+"\"}}}";
            assertThrows(IllegalArgumentException.class,()->JsonPlanParser.parse(json),bad);
        }
    }
}
