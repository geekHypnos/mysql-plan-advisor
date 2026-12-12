package advisor.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadSettingsDefaultsTest {
    @TempDir Path dir;
    @Test void candidateColumnLimitDependsOnPolicyNotConfigFilePresence()throws Exception{
        var path=dir.resolve("options.json");
        for(String contents:new String[]{"{}","{\"index-prefix\":\"custom_\"}"}){
            Files.writeString(path,contents);
            for(Path config:new Path[]{null,path}){
                var settings=WorkloadSettings.read(config,null);
                assertEquals(3,settings.withFixedIndexPolicy(false).index().maxIndexColumns());
                assertEquals(5,settings.withFixedIndexPolicy(true).index().maxIndexColumns());
                assertEquals(3,settings.index().maxIndexColumns());
            }
        }
        for(int n:new int[]{0,1,3,5,16}){
            Files.writeString(path,"{\"max-index-cols-count\":"+n+"}");
            var settings=WorkloadSettings.read(path,null);
            assertEquals(n,settings.withFixedIndexPolicy(true).index().maxIndexColumns());
            assertEquals(n,settings.withFixedIndexPolicy(false).index().maxIndexColumns());
        }
    }
    @Test void sampleLimitsAreTypedBoundedAndRequestLocal()throws Exception{
        var file=dir.resolve("policy.json");
        for(String invalid:new String[]{"\"min-cardinality\":-1","\"min-cardinality\":100.1","\"min-cardinality\":1e999",
                "\"min-cardinality\":\"25\"","\"min-cardinality\":null","\"max-total-rows\":4.5","\"max-total-rows\":-1",
                "\"max-total-rows\":18446744073709551616","\"max-total-rows\":true"}){
            Files.writeString(file,"{"+invalid+"}");
            assertThrows(IllegalArgumentException.class,()->WorkloadSettings.read(file,null),invalid);
        }
        Files.writeString(file,"{\"min-cardinality\":100,\"max-total-rows\":18446744073709551615}");
        var policy=WorkloadSettings.read(file,null).withFixedIndexPolicy(true);
        assertEquals(100d,policy.minCardinality());assertEquals("18446744073709551615",policy.samplingCap().toString());
        assertNull(WorkloadSettings.read(null,null).samplingCap());
        assertNull(WorkloadSettings.read(null,null).minCardinality());
    }
}
