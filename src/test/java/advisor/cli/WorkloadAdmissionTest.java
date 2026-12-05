package advisor.cli;

import java.util.*;
import org.junit.jupiter.api.Test;
import advisor.workload.PtDigestReader.Template;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadAdmissionTest {
    Template t(String s){return new Template("AB","fp",1,BigDecimal.ONE,s,null,null);}
    WorkloadTarget target(String s,String schema){return new WorkloadTarget("jdbc:mysql://localhost:3306/clone","reader","source",
        Map.of("AB",new WorkloadTarget.Attestation(schema,WorkloadTarget.sha(s))));}
    @Test void rejectBeforeJdbc(){
        var sql=GroupedYearComparisonTest.SQL;
        assertNull(target(sql,"source").reject(t(sql)));
        assertEquals("UNBOUND_PARAMETER",target("SELECT id FROM t WHERE id=?","source").reject(t("SELECT id FROM t WHERE id=?")).code());
        assertEquals("SCHEMA_AMBIGUOUS",target(sql,"other").reject(t(sql)).code());
        assertEquals("SAMPLE_NOT_CONFIRMED",target(sql+" WHERE flag=1","source").reject(t(sql)).code());
        assertEquals("NO_SAMPLE",target(sql,"source").reject(t(null)).code());
        for(var unsafe:List.of("UPDATE t SET flag=1","SELECT id FROM t; SELECT id FROM t","SELECT * FROM other.t")){
            assertNotNull(target(unsafe,"source").reject(t(unsafe)),unsafe);
        }
    }
    @Test void rejectUrlOptionsAndInactiveSchemaBeforeConnecting(){
        for(String url:List.of("jdbc:mysql://host/clone?options=x","jdbc:mysql://host/","jdbc:mysql://h1,h2/clone"))
            assertThrows(IllegalArgumentException.class,()->new WorkloadTarget(url,"reader","source",Map.of()));
    }
}
