package advisor.cli;
import java.io.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class InspectCliTest {
    @TempDir Path dir;
    @Test void noJdbcOrCredentialsNeeded() throws Exception {
        var sql=Files.writeString(dir.resolve("q"),"select * from a where year(id)=?");
        var plan=Files.writeString(dir.resolve("p"),"{\"query_block\":{\"message\":\"fixture\"}}");
        var out=new StringWriter();
        assertEquals(0,Main.run(new String[]{"inspect","--sql-file",sql.toString(),"--explain-file",plan.toString(),"--format","json"},
            Reader.nullReader(),new PrintWriter(out),new PrintWriter(System.err),(u,n,p)->{throw new AssertionError("JDBC opened");}));
        assertTrue(out.toString().contains("NON_SARGABLE_PREDICATE"));
        assertTrue(out.toString().contains("未绑定参数"));
    }
}
