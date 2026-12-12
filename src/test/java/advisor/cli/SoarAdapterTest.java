package advisor.cli;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SoarAdapterTest {
    final String valid="{\"revision\":\"c12ae96ca63adac5eda38ca07b6d0fdf33a8552b\",\"status\":\"OK\",\"findings\":[{\"code\":\"COL.001\",\"level\":\"L1\",\"upstreamPosition\":0}]}";
    @Test void validatesProtocolAndPublishesOnlyKnownFields() throws Exception{
        assertEquals("COL.001",SoarAdapter.decode(valid.getBytes()).at("/findings/0/code").asText());
        for(String bad:new String[]{valid.replace("COL.001","private-value"),valid.replace("L1","L10"),valid.replace("c12ae96","0000000"),valid+"{}",valid.replace(":0",":-1")})
            assertThrows(Exception.class,()->SoarAdapter.decode(bad.getBytes()));
        var extra=valid.replace("\"status\":","\"rawSql\":\"secret\",\"status\":");
        assertFalse(SoarAdapter.decode(extra.getBytes()).toString().contains("secret"));
    }
}
