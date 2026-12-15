package advisor.cli;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.cli.GroupedYearComparison.*;

class GroupPageCliTest {
    @Test void emptyResultIsNotGain()throws Exception{
        var trials=AutomaticTrials.run(1,i->new Result(new Rows(Map.of(),List.of(),0),new Run(1L,i==0?10d:1d,null)));
        var item=WorkloadOnline.JSON.createObjectNode();
        var opt=item.putObject("optimization");
        opt.putObject("baseline");opt.putArray("candidates").addObject().put("id","C1");
        AutomaticReport.measured(item,trials,true);
        assertEquals("EMPTY_RESULT",opt.at("/decision/reasonCode").asText());
        assertTrue(opt.at("/decision/winner").isNull());
        assertEquals(8,opt.at("/candidates/0/rounds").size());
    }
}
