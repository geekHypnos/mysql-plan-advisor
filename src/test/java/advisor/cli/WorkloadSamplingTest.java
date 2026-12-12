package advisor.cli;
import advisor.core.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
class WorkloadSamplingTest {
    @Test void distinguishMeasuredRatiosDeclaredUniquenessAndMissingData(){
        var result=new SampledIndexes(List.of(),List.of(new SampledIndexes.Count("t","state",2,4)),
                List.of(new SampledIndexes.UniqueColumn("t","id")),List.of("其他列未采样。"));
        var node=WorkloadSampling.summary(result,4,50);
        assertEquals(2,node.at("/counts/0/distinctNonNull").asInt());assertEquals(4,node.at("/counts/0/rows").asInt());
        assertEquals(50d,node.at("/counts/0/percent").asDouble());assertFalse(node.at("/uniqueColumns/0").has("rows"));
        assertEquals("id",node.at("/uniqueColumns/0/column").asText());assertEquals("PARTIAL",node.path("reasonCode").asText());
        assertEquals("NO_SAMPLING_EVIDENCE",WorkloadSampling.summary(new SampledIndexes(List.of(),List.of(),List.of(),List.of()),4,0).path("reasonCode").asText());
    }
}
