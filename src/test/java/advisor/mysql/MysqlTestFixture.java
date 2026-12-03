package advisor.mysql;

import java.util.Map;
import org.testcontainers.containers.MySQLContainer;

final class MysqlTestFixture {
    private MysqlTestFixture() {}

    static MySQLContainer<?> container(String image) {
        var db = new MySQLContainer<>(image);
        // Opt-in for slow external disks: only disposable SQL rows live in guest RAM.
        if (Boolean.parseBoolean(System.getenv("MYSQL_ADVISOR_IT_TMPFS"))) {
            db.withTmpFs(Map.of("/var/lib/mysql", "rw,size=768m"));
            db.withStartupTimeoutSeconds(240);
        }
        return db;
    }
}
