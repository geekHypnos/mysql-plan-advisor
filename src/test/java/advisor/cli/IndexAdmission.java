package advisor.cli;

import advisor.core.*;
import advisor.internal.IndexEvidence;
import java.util.*;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;

public final class IndexAdmission {
    public static OptimizationCandidates.Choice issue(Connection c,int id,String sql)throws SQLException{
        if(id!=0 && id!=214)return null;
        var handle=new MysqlAdvisor().prepareAutomatic(sql,AnalyzeOptions.DEFAULT,
            id==0?AutomaticShape.Kind.rows:AutomaticShape.Kind.group2);
        boolean valid=false;
        if(id==0){
            var guard=CheckedRowQuery.parseAutomatic(sql);
            assertTrue(guard.confirm(c));
            try(var s=c.createStatement()){
                s.setQueryTimeout(5);
                valid=AutomaticComparison.validDates(s,guard.table(),guard.dateColumn());
            }
        }
        var out=handle.inspectAutomatic(c,valid).alternatives();
        assertEquals(1,out.choices().size(),"UNSAFE_REWRITE: "+out);
        var choice=out.choices().getFirst();
        if(id==0){
            var target=CheckedRowQuery.parseAutomatic(choice.sql());
            assertEquals("orders",target.table());
            assertTrue(target.confirm(c));
        }
        handle.explainGenerated(c,choice.sql());
        return choice;
    }
    public static List<IndexCandidate> proposals(Connection c,int id,String sql)throws SQLException{
        var options=id==214?AnalyzeOptions.DEFAULT.withFixedSortPolicy(1):AnalyzeOptions.DEFAULT.withFixedSortPolicy();
        var evidence=new ArrayList<IndexEvidence>();
        var report=new MysqlAdvisor().prepareWorkloadQueryIndexes(sql,options).inspectForWorkload(c,evidence);
        if(id==213)assertTrue(evidence.stream().anyMatch(e->e.status().equals("EXISTING_PREFIX_COVERS")),evidence::toString);
        return report.indexCandidates();
    }
}
