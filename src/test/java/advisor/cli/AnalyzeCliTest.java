package advisor.cli;

import advisor.mysql.BorrowedConnectionTest.Fake;
import static advisor.mysql.BorrowedConnectionTest.SQL;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class AnalyzeCliTest {
    @TempDir Path dir;
    final StringWriter out=new StringWriter(),err=new StringWriter();
    final Fake f=new Fake();int opens;
    int run(String sql,String format) throws Exception {
        Path file=Files.writeString(dir.resolve("query.sql"),sql);
        return Main.run(new String[]{"analyze","--url","jdbc:mysql://localhost/db","--user","reader","--password-stdin","--sql-file",file.toString(),"--format",format},
            new StringReader("secret123\n"),new PrintWriter(out,true),new PrintWriter(err,true),(url,user,pw)->{
                opens++;assertEquals("secret123",pw);return f.connection();});
    }
    @ParameterizedTest @ValueSource(strings={"json","text"})
    void formatsShareEvidence(String format) throws Exception {
        assertEquals(0,run(SQL,format));assertEquals(1,f.closed);
        assertTrue(out.toString().contains("FULL_TABLE_SCAN"));assertTrue(out.toString().contains("root/table"));
        if(format.equals("json"))assertTrue(new ObjectMapper().readTree(out.toString()).at("/findings/0/evidence").isArray());
        assertFalse((out.toString()+err).contains("secret123"));
    }
    @ParameterizedTest @ValueSource(strings={"json","text"})
    void showsPrefixWithoutModifyingColumnIdentity(String format)throws Exception{
        f.expectedSql="SELECT id FROM t WHERE id='x'";
        f.columnRows=java.util.Collections.singletonList(new String[]{"id","varchar","NO","255","1020",null,null,null,"4"});
        assertEquals(0,run(f.expectedSql,format));
        if(format.equals("json")){
            var c=new ObjectMapper().readTree(out.toString()).at("/indexCandidates/0");
            assertEquals("id",c.at("/columns/0").textValue());assertEquals(191,c.at("/prefixLengths/id").intValue());
        }else assertTrue(out.toString().contains("t(id(191))"));
    }
    @Test void invalidSqlDoesNotOpenConnection() throws Exception {
        assertNotEquals(0,run("delete from t","text"));assertEquals(0,opens);assertTrue(out.toString().isEmpty());
    }
    @Test void errorClosesCliConnection() throws Exception {
        f.queryFails=true;assertNotEquals(0,run(SQL,"text"));assertEquals(1,f.closed);assertFalse(err.toString().contains("secret123"));
    }
}
