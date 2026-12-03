package advisor.cli;
import java.io.*;
import java.nio.file.*;
import java.sql.SQLException;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class VerifyCliTest {
    @TempDir Path dir;
    @ParameterizedTest @ValueSource(strings={"0ms","-1s","3","9999999999999999999999s","1s"})
    void timeoutAndFailureDoNotLeakSecrets(String timeout)throws Exception{
        var out=new StringWriter();var err=new StringWriter();int[] opens={0};
        int rc=Main.run(new String[]{"verify","--url","jdbc:mysql://localhost/db","--user","reader","--password-stdin",
            "--sql-file",Files.writeString(dir.resolve("q"),"select 1").toString(),"--format","json","--timeout",timeout},
            new StringReader("secret-fixture\n"),new PrintWriter(out,true),new PrintWriter(err,true),(url,user,password)->{
                opens[0]++;throw new SQLException(password);
            });
        assertNotEquals(0,rc);assertEquals(timeout.equals("1s")?1:0,opens[0]);
        assertTrue(out.toString().isEmpty());assertFalse(err.toString().isBlank());assertFalse(err.toString().contains("secret-fixture"));
    }
}
