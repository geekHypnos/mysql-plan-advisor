package advisor.cli;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class FixedGroupedColumnsTest {
    @TempDir Path dir;
    @Test void implicitAliasUsesAdjacentIdTokensAndOrUsesFixedOperatorMeaning()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        for(var e:Map.of("SELECT x y FROM t",true,"SELECT f(x) y FROM t",false,
                "SELECT 1 y FROM t",false,"SELECT `select` `order` FROM t",true,"SELECT a AS b FROM t",false,"SELECT id, data INTO @x, @y FROM t LIMIT 1",false).entrySet()){
            var row=cli.json.readTree(cli.run(e.getKey(),"--soar-rule-policy").out()).at("/items/0");
            assertEquals(e.getValue(),row.path("findings").findValuesAsText("code").contains("ALI.001"),e.getKey());
        }
        for(var e:Map.of("SELECT a || b FROM t",true,"SELECT a FROM t WHERE a=b OR b=c=d",false,
                "SELECT 'a || b' FROM t",false).entrySet()){
            var row=cli.json.readTree(cli.run(e.getKey(),"--soar-rule-policy").out()).at("/items/0");
            assertEquals(e.getValue(),row.path("findings").findValuesAsText("code").contains("ARG.008"),e.getKey());
        }
    }
    @Test void quotedNonAsciiAndLiteralsStillHaveSelectTrees()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        for(var e:Map.of("col AS 列",false,"col AS `列`",true,"'列'",true).entrySet()){
            var row=cli.json.readTree(cli.run("SELECT "+e.getKey()+" FROM t","--soar-rule-policy").out()).at("/items/0");
            assertEquals(e.getValue(),row.path("findings").findValuesAsText("code").contains("CLA.001"));
            assertFalse(row.path("findings").findValuesAsText("code").contains("ERR.000"));
        }
    }
    @Test void partialCreateKeepsRawNoKeyCheckSeparateFromTableSpec()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        for(var e:Map.of("status INT",true,"`status` INT",false,"k ENUM('a','b')",false,
                "active BOOLEAN",true,"active TINYINT(1)",false,"a TEXT, FULLTEXT KEY ix(a)",true).entrySet()){
            String q="CREATE TABLE t("+e.getKey()+")";
            var row=cli.json.readTree(cli.run(q,"--soar-rule-policy").out()).at("/items/0");
            var codes=row.path("findings").findValuesAsText("code");
            assertEquals(!e.getValue(),codes.contains("CLA.011"),q);
            assertEquals(!e.getValue(),codes.contains("KEY.007"),q);
            assertEquals(e.getValue(),codes.contains("KEY.002"),q);
        }
    }
    @Test void callbackUsesColumnNamesNotMysqlDependenciesOrOrdinals()throws Exception{
        var cli=new WorkloadRewriteTest();cli.dir=dir;
        for(var e:Map.ofEntries(Map.entry("x,y|1",false),Map.entry("x|y-x",false),Map.entry("x-y y|y",true),
                Map.entry("f(x) y|y",false),Map.entry("x|f(y)",false),Map.entry("*,x|x",false),
                Map.entry("x,*|x",true),Map.entry("t.*|x",false),Map.entry("x*y|x,y",true),
                Map.entry("sum(y)|x",false),Map.entry("X|x",true),Map.entry("x|y having exists(select 1 from s)",false)).entrySet()){
            String[] p=e.getKey().split("\\|");String q="SELECT "+p[0]+" FROM t GROUP BY "+p[1];
            var row=cli.json.readTree(cli.run(q,"--soar-rule-policy").out()).at("/items/0");
            assertEquals(e.getValue(),row.path("findings").findValuesAsText("code").contains("RES.001"),q);
            assertTrue(row.path("candidates").isEmpty(),q);
        }
        var nativeRow=cli.json.readTree(cli.run("select x,y from t group by 1").out()).at("/items/0");
        assertTrue(nativeRow.path("findings").findValuesAsText("code").contains("RES.001"));
    }
}
