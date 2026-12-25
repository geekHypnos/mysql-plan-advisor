package advisor.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class ReportIndexTest {
    private final MysqlAdvisor advisor=new MysqlAdvisor();

    @ParameterizedTest @ValueSource(strings={
        "SELECT p.name, SUM(p.price*o.n) AS sales FROM p JOIN o ON p.id=o.pid GROUP BY p.name",
        "SELECT AVG(price*n) FROM o",
        "SELECT name,SUM(n) FROM o GROUP BY name ORDER BY SUM(n) DESC LIMIT 1",
        "SELECT ROUND(SUM(p*n)/(SELECT ROUND(SUM(p*n),2) FROM o)*100,2) FROM o",
        "SELECT ROUND(SUM(price*n),2) AS total FROM o",
        "SELECT ROUND(AVG(n),0) FROM o",
        "SELECT name FROM t GROUP BY name HAVING COUNT(id)>1"})
    void catalogOnly(String sql){
        assertTrue(advisor.prepareWorkloadQueryIndexes(sql,AnalyzeOptions.DEFAULT).catalogOnly());
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseOnline(sql));
        assertThrows(IllegalArgumentException.class,()->SelectGuard.parseForIndexHints(sql,true));
    }
    @ParameterizedTest @ValueSource(strings={
        "SELECT ROUND(SUM(n)/(SELECT sleep(1) FROM o)*100,2) FROM o",
        "SELECT SUM(price*sleep(1)) FROM t","SELECT SUM(price*n) FROM x.t",
        "SELECT SUM(price*n) FROM t FOR UPDATE","SELECT AVG(price*n) FROM t WHERE id=?",
        "SELECT ROUND(AVG(n),?) FROM t","SELECT SUM(price*n) FROM t; DELETE FROM t"})
    void noEscape(String sql){
        assertThrows(IllegalArgumentException.class,()->advisor.prepareWorkloadQueryIndexes(sql,AnalyzeOptions.DEFAULT));
    }
}
