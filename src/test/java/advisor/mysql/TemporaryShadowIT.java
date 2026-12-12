package advisor.mysql;

import advisor.core.*;
import java.sql.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class TemporaryShadowIT {
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void sessionObjectIdentityControlsSuggestions(String version) throws Exception {
        try(var db=new PinnedSoarVirtualOracleIT().db(version)){
            db.start();
            try(var c=db.createConnection("");var s=c.createStatement();var other=db.createConnection("")){
                s.execute("CREATE TABLE events(d DATE, tag INT, KEY by_date(d),KEY by_date_tag(d,tag))");
                var sdk=new MysqlAdvisor();
                String sql="SELECT * FROM fixture.events WHERE YEAR(d)=2024 AND tag=1";
                s.execute("CREATE TEMPORARY TABLE events(d VARCHAR(20), tag INT, INDEX(tag))");
                var shadowPage=sdk.reviewSchemaIndexes(c,"fixture",null,1);
                var persistentPage=sdk.reviewSchemaIndexes(other,"fixture",null,1);
                assertTrue(shadowPage.tables().getFirst().overlaps().isEmpty());assertFalse(shadowPage.tables().getFirst().warnings().isEmpty());
                assertEquals(1,persistentPage.tables().getFirst().overlaps().size());
                for(String query:new String[]{sql,sql.replace("fixture.","")}){
                    var planned=sdk.prepareAnalysis(query).inspect(c);
                    var shadow=planned.report();assertTrue(planned.metadataWarningCount()>0);
                    assertTrue(shadow.rewriteCandidates().isEmpty());
                    assertTrue(shadow.indexCandidates().isEmpty());
                    assertTrue(shadow.warnings().stream().anyMatch(w->w.contains("events")));
                    assertTrue(shadow.findings().stream().anyMatch(f->f.code().equals("NON_SARGABLE_PREDICATE")));
                }
                assertEquals(1,sdk.analyze(other,sql,AnalyzeOptions.DEFAULT).rewriteCandidates().size());
                s.execute("DROP TEMPORARY TABLE events");
                var planned=sdk.prepareAnalysis(sql).inspect(c);assertEquals(0,planned.metadataWarningCount());
                var restored=planned.report();
                assertEquals(1,restored.rewriteCandidates().size());assertEquals(1,restored.indexCandidates().size());
            }
        }
    }
}
