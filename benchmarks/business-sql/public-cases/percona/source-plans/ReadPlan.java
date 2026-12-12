import advisor.core.MysqlAdvisor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;

class ReadPlan {
    public static void main(String[] args) throws Exception {
        var report = new MysqlAdvisor().inspectTraditionalPlan(Files.readString(Path.of(args[0])));
        System.out.println(new ObjectMapper().writeValueAsString(report));
    }
}
