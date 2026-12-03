package advisor.core;

import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class OfflineParserLifecycleTest {
    public static void main(String[] args){
        var sdk=new MysqlAdvisor();
        for(int i=0;i<3;i++){
            try{sdk.reviewSql("SELECT 1 FROM )");}
            catch(IllegalArgumentException expected){continue;}
            throw new AssertionError("expected parser rejection");
        }
        System.out.println("REVIEW_RETURNED");
        // Deliberately no System.exit: rejected input must not leave a non-daemon worker.
    }

    @Test void rejectedOfflineSqlDoesNotKeepCallingJvmAlive(@TempDir Path dir) throws Exception {
        var log=dir.resolve("child.log");
        var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-XX:ActiveProcessorCount=2","-Xmx64m","-cp",System.getProperty("java.class.path"),
            OfflineParserLifecycleTest.class.getName()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try{
            boolean ended=proc.waitFor(5,TimeUnit.SECONDS);
            assertTrue(Files.readString(log).contains("REVIEW_RETURNED"),()->"child did not finish review: "+log);
            assertTrue(ended,"review returned but the JVM still has live non-daemon workers");
            assertEquals(0,proc.exitValue());
        }finally{if(proc.isAlive()){proc.destroyForcibly();proc.waitFor(5,TimeUnit.SECONDS);}}
    }
}
