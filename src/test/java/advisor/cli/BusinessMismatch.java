package advisor.cli;

import java.sql.Statement;
import static advisor.cli.GroupedYearComparison.*;
import static org.junit.jupiter.api.Assertions.*;

/** Deliberately damage only the fixed synthetic EXISTS target, never the product builder. */
public final class BusinessMismatch {
    public static void check(Statement reader,String source,String target)throws Exception{
        String broken=target.replace(" GROUP BY b.k","");
        check(reader,source,target,broken,false);
    }
    public static void check(Statement reader,String source,String target,String broken,boolean ordered)throws Exception{
        assertNotEquals(target,broken);
        var trials=AutomaticTrials.run(1,i->{
            try(var rs=reader.executeQuery(i==0?source:broken)){
                return new Result(projectedRows(rs,ordered),new Run(null,null,"TEST"));
            }
        });
        var item=WorkloadOnline.JSON.createObjectNode();
        var opt=item.putObject("optimization");
        opt.putObject("baseline");
        opt.putArray("candidates").addObject().put("id","C1");
        AutomaticReport.measured(item,trials);
        assertEquals("RESULT_MISMATCH",item.at("/verification/reasonCode").asText());
        assertTrue(opt.at("/decision/winner").isNull());
    }
}
