package advisor.mysql;

import advisor.cli.DualIndexFaultFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static advisor.mysql.WorkloadReleaseIT.*;
import static org.junit.jupiter.api.Assertions.*;

/** Disposable synthetic replicas. Only the reader credentials cross the process boundary. */
class DualIndexIT {
    private static final String RUN=UUID.randomUUID().toString();
    private static final String DATE="SELECT id FROM orders WHERE DATE(created_at)='2024-02-29'";
    private static final String PLAIN="SELECT id FROM orders WHERE state=1";

    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44","8.4.4"})
    void packaged(String version)throws Exception{
        IndexLabFixture.engine();
        var image=MysqlTestFixture.container(IndexLabFixture.version(version)).withDatabaseName("fixture")
            .withPassword("local-fixture").withImagePullPolicy(img->false);
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        var dir=Files.createDirectories(Path.of("target","dual-index-v061",version));
        var report=M.createObjectNode().put("version",version).put("jar",jarSha256()).put("runId",RUN);
        try{
            assertTimeoutPreemptively(Duration.ofMinutes(20),()->{
                image.start();
                var url="jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture";
                try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());
                    var s=admin.createStatement()){
                    s.setQueryTimeout(120);
                    try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                    seed(s);
                    new Matrix(s,url,Files.createTempDirectory(dir,"run-"),report.putObject("cases"),
                        report.putObject("requests")).exercise();
                }
            });
        }finally{assertTimeoutPreemptively(Duration.ofSeconds(60),image::close);}
        assertEquals(report.path("jar").asText(),jarSha256());
        M.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("report.json").toFile(),report);
    }

    private static void seed(Statement s)throws Exception{
        s.execute("SET SESSION sql_log_bin=0");
        IndexExperimentIT.seed(s);
        s.execute("CREATE DATABASE replica");
        s.execute("GRANT SELECT ON replica.* TO 'reader'@'%'");
        s.execute("CREATE TABLE orders(id INT PRIMARY KEY,created_at DATETIME(6),state INT) ENGINE=InnoDB");
        s.execute("INSERT INTO orders SELECT id,created_at,IF(id%1000=1,1,3) FROM dates");
        s.execute("CREATE TABLE g_scale(id INT PRIMARY KEY,tenant_id INT,state INT,active INT,amount INT) ENGINE=InnoDB");
        s.execute("INSERT INTO g_scale SELECT n+1,IF(n<90000,1,n),n%10,1,n%100 FROM "+
            "(SELECT a.id-1+1000*(b.id-1) n FROM seed a JOIN seed b ON b.id<=100) nums");
        for(String table:List.of("orders","g_scale")){
            s.execute("CREATE TABLE replica."+table+" LIKE "+table);
            s.execute("INSERT INTO replica."+table+" SELECT * FROM "+table);
        }
        s.execute("CREATE INDEX idx_created_at ON replica.orders(created_at)");
        s.execute("CREATE INDEX idx_tenant_id ON replica.g_scale(tenant_id)");
        s.execute("ANALYZE TABLE orders,replica.orders,g_scale,replica.g_scale");
        s.execute("SET GLOBAL log_output='TABLE'");
    }

    private static void wide(Statement s)throws SQLException{
        var ddl=new StringBuilder("CREATE TABLE wide_probe(id INT PRIMARY KEY,tag INT,payload JSON,notes TEXT");
        for(int i=0;i<32;i++)ddl.append(",pad").append(i).append(" TINYINT");
        s.execute(ddl+") ENGINE=InnoDB");
        s.execute("CREATE TABLE replica.wide_probe LIKE wide_probe");
        // Bound undo space on the disposable 768 MiB tmpfs.
        for(int i=0;i<1000;i+=50){
            int n=s.executeUpdate("INSERT INTO wide_probe(id,tag) SELECT n,n FROM "+
                "(SELECT a.id+1000*(b.id-1) n FROM seed a JOIN seed b ON b.id BETWEEN "+(i+1)+" AND "+(i+50)+") nums ORDER BY n");
            assertEquals(50000,n);
            assertEquals(n,s.executeUpdate("INSERT INTO replica.wide_probe(id,tag) SELECT id,tag FROM wide_probe WHERE id>"+(1000*i)));
        }
        s.execute("CREATE INDEX idx_tag ON replica.wide_probe(tag)");
        s.execute("ANALYZE TABLE wide_probe,replica.wide_probe");
    }

    private record Matrix(Statement admin,String url,Path run,ObjectNode cases,ObjectNode requests){
        void exercise()throws Exception{
            compare("date",DATE,"idx_created_at",50,true);
            compare("group2",IndexLabFixture.cases().get(214).sql(),"idx_tenant_id",1,true);
            compare("multiple",DATE+" AND (state=1 OR state=2)","idx_created_at",50,null);
            admin.execute("ALTER TABLE replica.orders DROP KEY idx_created_at, ADD KEY idx_state(state)");
            admin.execute("ANALYZE TABLE replica.orders");
            compare("noRewrite",PLAIN,"idx_state",50,false);
            var one=compare("unselected","SELECT id FROM orders WHERE id=1","idx_state",1,false);
            for(var round:one.required("rounds"))assertFalse(round.at("/C/selectedNewKey").asBoolean(true));

            wide(admin);
            compare("wide","SELECT id FROM wide_probe WHERE tag=777777","idx_tag",1,false);
            admin.execute("DELETE FROM replica.orders WHERE id=2");
            compare("distribution",PLAIN,"idx_state",50,false);
            admin.execute("UPDATE replica.orders SET state=3 WHERE id=1");
            rejected("mismatch","SOURCE_RESULT_MISMATCH");
            admin.execute("UPDATE replica.orders SET state=1 WHERE id=1");

            admin.execute("GRANT UPDATE ON replica.* TO 'reader'@'%'");
            rejected("unsafe","TARGET_NOT_READ_ONLY");
            admin.execute("REVOKE UPDATE ON replica.* FROM 'reader'@'%'");
            DualIndexFaultFixture.check(args("fault",PLAIN,"idx_state"),admin);
            noSessions(admin);

            admin.execute("REVOKE SELECT ON performance_schema.events_statements_history FROM 'reader'@'%'");
            var partial=compare("counters",PLAIN,"idx_state",50,false);
            assertEquals("INCONCLUSIVE",partial.path("readVerdict").asText());
            for(var round:partial.required("rounds"))for(String key:List.of("A","C")){
                for(var sample:round.required(key).required("rounds")){
                    assertEquals("COUNTERS_PERMISSION_DENIED",sample.path("reasonCode").asText());
                    assertFalse(sample.hasNonNull("serverMs")||sample.hasNonNull("rowsExamined"));
                }
            }
            admin.execute("CREATE INDEX idx_before ON orders(state,created_at)");
            admin.execute("CREATE INDEX idx_before ON replica.orders(state,created_at)");
            rejected("covered","EXISTING_PREFIX_COVERS");
        }

        String[] args(String name,String sql,String index)throws Exception{
            Path path=Files.writeString(run.resolve(name+".sql"),sql);
            var flags=new ArrayList<>(List.of("compare","--isolated-readonly","--password-stdin","--url",url,
                "--user","reader","--sql-file",path.toString(),"--index-schema","replica","--expect-index",index));
            if(name.equals("group2"))flags.addAll(List.of("--auto-shape","group2"));
            if(name.equals("date"))flags.addAll(List.of("--save-json",run.resolve("private.json").toString()));
            return flags.toArray(String[]::new);
        }

        JsonNode invoke(String name,String sql,String index,int exit)throws Exception{
            admin.execute("TRUNCATE TABLE mysql.general_log");
            admin.execute("SET GLOBAL general_log=ON");
            JsonNode root;
            try{root=AutoOptimizeIT.cli(run,name,exit,args(name,sql,index));}
            finally{admin.execute("SET GLOBAL general_log=OFF");noSessions(admin);}
            String output=root+Files.readString(run.resolve(name+".err"));
            for(String token:List.of("fixture","replica","reader","jdbc:mysql","wide_probe","orders","g_scale",
                    "2024-02-29","777777",index,"_private","SELECT id"))
                assertFalse(output.contains(token),name+": "+token);
            var result=root.required("dualCompare");
            cases.set(name,result);
            requests.set(name,audit(admin));
            return result;
        }

        void rejected(String name,String reason)throws Exception{
            var result=invoke(name,PLAIN,"idx_state",1);
            assertTrue(result.required("reasonCodes").toString().contains(reason),result::toString);
            assertNotEquals("MATCH",result.path("resultEquality").asText());
            assertFalse(result.path("readVerdict").asText().contains("GAIN"));
        }

        JsonNode compare(String name,String sql,String index,int rows,Boolean rewrite)throws Exception{
            var result=invoke(name,sql,index,0);
            assertEquals("RESULT_ONLY",result.path("dataCheck").asText());
            assertEquals("UNVERIFIED",result.path("datasetEquality").asText());
            assertEquals("MATCH",result.path("resultEquality").asText());
            assertEquals("UNKNOWN",result.path("writeCost").asText());
            assertEquals(2,result.required("rounds").size());
            assertEquals(4,requests.path(name).size());
            if(name.equals("wide"))for(var connection:requests.required(name))
                assertEquals(9,connection.required("WIDE_SAMPLE").intValue());
            if(name.equals("date")){
                var saved=M.readTree(run.resolve("private.json").toFile());
                assertFalse(saved.toString().contains("fixture-pass"));
                assertEquals(sql,saved.findValue("sourceSql").asText());
                assertTrue(saved.findValue("candidateSql").toString().contains("2024-03-01"));
            }
            for(var round:result.required("rounds")){
                boolean four=round.hasNonNull("B");
                if(rewrite!=null)assertEquals(rewrite.booleanValue(),four,result::toString);
                assertEquals(four,round.hasNonNull("D"));
                for(String cell:four?List.of("A","B","C","D"):List.of("A","C")){
                    var sample=round.required(cell);
                    assertEquals(rows,sample.required("resultRows").intValue());
                    assertEquals(8,sample.required("rounds").size());
                }
            }
            return result;
        }
    }

    private static void noSessions(Statement s)throws SQLException{
        DualIndexFaultFixture.awaitClosed(s);
    }

    private static JsonNode audit(Statement s)throws SQLException{
        var counts=new TreeMap<Long,ObjectNode>();
        try(var r=s.executeQuery("SELECT thread_id,command_type,argument FROM mysql.general_log WHERE user_host LIKE 'reader[%'")){
            while(r.next()){
                var commands=counts.computeIfAbsent(r.getLong(1),k->M.createObjectNode());
                String verb=r.getString(2);
                if("Query".equals(verb)){
                    String query=r.getString(3).replaceFirst("(?s)^/\\*.*?\\*/","").strip().toUpperCase(Locale.ROOT);
                    verb=query.split("\\s+",2)[0];
                    assertTrue(Set.of("SELECT","SHOW","EXPLAIN","SET","START","ROLLBACK").contains(verb),query);
                    if(verb.equals("SELECT")&&query.replace("`","").contains("FROM WIDE_PROBE")){
                        assertTrue(query.equals("SELECT ID FROM WIDE_PROBE WHERE TAG=777777")||
                            query.endsWith("LIMIT 0")||query.endsWith("WHERE 1=0"),query);
                        if(query.endsWith("TAG=777777"))verb="WIDE_SAMPLE";
                    }
                }else assertTrue(Set.of("Connect","Quit").contains(verb),verb);
                commands.put(verb,commands.path(verb).asInt()+1);
            }
        }
        assertFalse(counts.isEmpty());
        return M.valueToTree(counts.values());
    }
}
