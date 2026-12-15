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
    @Test void groupAndPageOnlyReplacePermittedLiterals(){
        var g=GroupPushTest.BASE;
        var p="SELECT o.id FROM orders o ORDER BY o.state,o.id LIMIT 1000,20";
        var group=prepare(g,"group2");var page=prepare(p,"page2");
        assertTrue(group.sameReplayShape(prepare(g.replace("=7","=8"),"group2")));
        assertFalse(group.sameReplayShape(prepare(g.replace(">=2",">=3"),"group2")));
        assertFalse(group.sameReplayShape(prepare(g.replace("=7","=07"),"group2")));
        assertTrue(page.sameReplayShape(prepare(p.replace("1000","2000"),"page2")));
        assertFalse(page.sameReplayShape(prepare(p.replace(",20",",25"),"page2")));
        assertFalse(page.sameReplayShape(prepare(p.replace("o.state","o.state DESC"),"page2")));
    }
}
