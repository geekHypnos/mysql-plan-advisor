package advisor.cli;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DualIndexCliTest {
    @TempDir Path dir;
    @Test void malformedTargetsNeverOpenOrFallBack()throws Exception{
        var sql=Files.writeString(dir.resolve("q"),"SELECT id FROM orders WHERE state=1");
        for(String change:List.of("--isolated-readonly","--auto-optimize","--password-stdin","--expect-index","--index-schema",
                "--allow-data-check","--data-check","url?x","url;other","name/other","name?x")){
            var args=new ArrayList<>(List.of("compare","--password-stdin","--isolated-readonly","--auto-optimize","--sql-file",sql.toString(),
                "--url","jdbc:mysql://localhost/base","--user","sentinel","--index-schema","copydb","--expect-index","key1"));
            if(change.startsWith("url"))args.set(args.indexOf("--url")+1,"jdbc:mysql://localhost/"+change);
            else if(change.startsWith("name"))args.set(args.indexOf("--expect-index")+1,change);
            else if(!args.contains(change))args.add(change);
            else{
                if(Set.of("--expect-index","--index-schema").contains(change))args.remove(args.indexOf(change)+1);
                args.remove(change);
            }
            var out=new StringWriter();
            assertEquals(2,Main.run(args.toArray(String[]::new),new StringReader("sentinel"),new PrintWriter(out,true),
                new PrintWriter(out,true),(a,b,c)->{throw new AssertionError("unexpected JDBC");}),change);
            assertFalse(out.toString().contains("sentinel"));
        }
    }
}
