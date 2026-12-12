package advisor.cli;
import advisor.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadSchemaIndexesTest {
    @Test void failedTableDoesNotDiscardNeighborsAndIsNotACleanNegative(){
        var failed=new ExistingIndexReport("db.bad",List.of(),List.of("synthetic"),List.of(),ExistingIndexReport.Status.INDEX_READ_FAILED);
        var complete=new ExistingIndexReport("db.ok",List.of(),List.of());
        var page=new SchemaIndexPage("db",List.of(failed,complete),null,List.of());
        var result=new WorkloadSchemaIndexes(2,null,"bad:a:b").describe(page,null);
        assertEquals("PARTIAL",result.path("reasonCode").asText());assertTrue(result.path("hasReadErrors").asBoolean());
        assertEquals("ERR.003",result.at("/tables/0/upstreamCode").asText());
        assertEquals("COMPLETE",result.at("/tables/1/reasonCode").asText());assertFalse(result.at("/tables/1").has("upstreamCode"));
        assertEquals("INCOMPLETE_METADATA",result.at("/dropPreview/reasonCode").asText());
        assertFalse(result.toString().contains("synthetic"));
    }
    @Test void completedPagePartitionsEveryVisibleTableButNeverClaimsASchemaTotal(){
        var statuses=ExistingIndexReport.Status.values();
        var reports=Arrays.stream(statuses).map(s->new ExistingIndexReport("db.t"+s.ordinal(),List.of(),List.of(),List.of(),s)).toList();
        var reviewer=new WorkloadSchemaIndexes(4,"before",null);
        var page=reviewer.describe(new SchemaIndexPage("db",reports,"later",List.of()),null);
        assertEquals("VISIBLE_BASE_TABLES_PAGE",page.path("scope").asText());
        assertEquals("before",page.path("after").asText());
        assertEquals(4,page.path("inspectedTableCount").asInt(-1));
        var empty=reviewer.describe(new SchemaIndexPage("db",List.of(),null,List.of()),null);
        for(String key:List.of("completeTableCount","partialTableCount","unconfirmedTableCount","failedTableCount")){
            assertEquals(1,page.path(key).asInt(-1),key);
            assertEquals(0,empty.path(key).asInt(-1),key);
        }
        assertEquals(0,empty.path("inspectedTableCount").asInt(-1));
    }
    @Test void unavailablePageIsNotAnObservedEmptyPage(){
        var root=WorkloadOnline.JSON.createObjectNode();
        root.putArray("items").addObject().putObject("verification").put("reasonCode","ANALYZE_ONLY");
        var target=new WorkloadTarget("jdbc:mysql://fixture.invalid/db","fixture","source",Map.of());
        int code=new WorkloadSchemaIndexes(3,"last",null).run(root,target,()->{throw new java.sql.SQLException("private failure");},System.nanoTime()+5_000_000_000L);
        var page=root.path("schemaIndexReview");
        assertEquals(1,code);
        assertEquals("ERR.003",page.path("upstreamCode").asText());
        assertEquals("last",page.path("after").asText());
        assertEquals("db",page.path("schema").asText());
        assertEquals(3,page.path("pageSize").asInt(-1));
        assertFalse(page.has("inspectedTableCount"));assertFalse(page.toString().contains("private failure"));
    }
    @Test void cursorAllowedButDropMustBeAnExactReviewedPair(){
        assertDoesNotThrow(()->new WorkloadSchemaIndexes(1,"needs`quote","orders:ix_a:ix_ab"));
        for(var spec:List.of("orders:PRIMARY:b","db.orders:a:b","orders:a:A","orders:a:b;drop","*:*:*"))
            assertThrows(IllegalArgumentException.class,()->new WorkloadSchemaIndexes(1,null,spec));
        assertThrows(IllegalArgumentException.class,()->new WorkloadSchemaIndexes(33,null,null));
        assertThrows(IllegalArgumentException.class,()->new WorkloadSchemaIndexes(1,"",null));
    }
    @Test void overlapIsNotPermissionToDropAndPageIsNotTheWholeSchema(){
        var part=new ExistingIndexReport.Part("a","A");
        var overlap=new ExistingIndexReport.Overlap("ix","ix_ab",ExistingIndexReport.Kind.LEFT_PREFIX,List.of(part),List.of(part,new ExistingIndexReport.Part("b","D")));
        var report=new ExistingIndexReport("db.orders",List.of(overlap),List.of());
        var page=new SchemaIndexPage("db",List.of(report),"orders",List.of());
        var json=new WorkloadSchemaIndexes(1,null,null).describe(page,null);
        assertEquals("orders",json.path("nextAfter").asText());
        assertEquals("D",json.at("/tables/0/overlaps/0/otherParts/1/direction").asText());
        assertFalse(json.toString().contains("DROP INDEX"));
        var outside=new WorkloadSchemaIndexes(1,null,"later:old:newer").describe(page,null);
        assertEquals("TABLE_NOT_IN_PAGE",outside.at("/dropPreview/reasonCode").asText());
    }
}
