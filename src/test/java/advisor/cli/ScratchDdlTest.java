package advisor.cli;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ScratchDdlTest {
    @Test void admittedDdlIsNarrowAndOneStatement(){
        for(String s:List.of("CREATE TABLE t(id INT PRIMARY KEY, a INT, INDEX ix(a)) ENGINE=InnoDB","ALTER TABLE t ADD COLUMN a INT",
                "ALTER TABLE t ADD INDEX ix(a)", "ALTER TABLE t ADD FOREIGN KEY (a) REFERENCES missing(id)"))
            assertTrue(ScratchDdl.allowed(s),s);
        for(String s:List.of("CREATE TABLE t AS SELECT 1","CREATE TABLE db.t(a INT)","CREATE TABLE t(a INT);DROP TABLE x",
                "ALTER TABLE t ADD COLUMN a INT DEFAULT foo()","CREATE TABLE t(a INT) ENGINE=MyISAM","DROP TABLE t",
                "ALTER TABLE t ADD COLUMN a INT /* comment */","ALTER TABLE t ADD COLUMN a INT\n\\q"))
            assertFalse(ScratchDdl.allowed(s),s);
    }
    @Test void interruptedOrTimedOutBuildIsNotAttributedToTheDdl(){
        for(var error:List.of("3024 (HY000)","1205 (HY000)","1317 (70100)","1213 (40001)","1053 (08S01)")){
            var row=ScratchDdl.observation(1,"ERROR "+error+" at line 1: private target detail",4);
            assertFalse(row.has("code"),error);assertFalse(row.has("observedServerError"));
            assertFalse(row.toString().contains("private"));assertEquals(4,row.path("statementIndex").asInt());
        }
    }
    @Test void onlyServerStatementErrorsGetUpstreamCodes(){
        var err=ScratchDdl.observation(1,"ERROR 1824 (HY000) at line 1: private identifier",1);
        assertEquals("REFERENCED_TABLE_UNAVAILABLE",err.path("causeCode").asText());
        assertEquals("ERR.001",err.path("code").asText());assertEquals(1824,err.path("mysqlErrno").asInt());
        assertFalse(err.toString().contains("private"));assertTrue(err.path("observedServerError").asBoolean());
        assertEquals("IDX.001",ScratchDdl.observation(1,"ERROR 1061 (42000) at line 1: Duplicate key name 'private'",2).path("code").asText());
        for(String message:List.of("ERROR 2002 (HY000): socket gone","docker: daemon unavailable","ERROR 1045 (28000): access denied"))
            assertFalse(ScratchDdl.observation(1,message,0).has("code"));
        assertFalse(ScratchDdl.observation(0,"",0).has("code"));
    }
}
