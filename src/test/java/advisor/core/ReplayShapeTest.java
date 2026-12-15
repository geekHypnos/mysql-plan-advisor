package advisor.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplayShapeTest {
    static MysqlAdvisor.PreparedAnalysis prepare(String sql,String kind){
        return new MysqlAdvisor().prepareAutomatic(sql,AnalyzeOptions.DEFAULT,AutomaticShape.Kind.valueOf(kind));
    }
    @Test void keepIdentifierCaseAndRequireDistinctValues(){
        String sql="SELECT a.id FROM Orders a LEFT JOIN tags b ON a.state=b.k WHERE DATE(a.created_at)='2024-02-29'";
        var q=prepare(sql,"outer");
        var next=sql.replace("02-29","03-01");
        assertTrue(q.sameReplayShape(prepare(next.replace(" FROM ","  FROM\n"),"outer")));
        assertFalse(q.sameReplayShape(prepare(next.replace("Orders","orders"),"outer")));
        assertFalse(q.sameReplayShape(prepare(next.replace("state","id"),"outer")));
        assertFalse(q.sameReplayShape(prepare(next.replace("a.","A.").replace("Orders a","Orders A"),"outer")));
        assertFalse(q.sameReplayShape(prepare(sql+" ;","outer")));
        assertFalse(q.sameReplayShape(prepare(next.replace("03-01","02-31"),"outer")));
    }
}
