import advisor.core.*;
import java.nio.file.*;
import java.sql.SQLException;

/** Check the guard on the published SQL text, not a reconstructed application's template. */
class GuardReview {
    static final class ReachedFactory extends SQLException {}
    public static void main(String[] args) throws Exception {
        var sdk=new MysqlAdvisor();
        System.out.println("id,fixture_online_guard");
        try(var files=Files.list(Path.of(args[0]))){
            for(var f:files.filter(p->p.toString().endsWith(".sql")).sorted().toList()){
                String sql=Files.readString(f), result;
                try{
                    sdk.analyzeOwned(()->{throw new ReachedFactory();},sql,AnalyzeOptions.DEFAULT);
                    throw new AssertionError("Should not acquire a connection");
                }catch(ReachedFactory expected){result="PASS";}
                catch(IllegalArgumentException refused){result="REFUSED";}
                System.out.println(f.getFileName().toString().replace(".sql","")+","+result);
            }
        }
    }
}
