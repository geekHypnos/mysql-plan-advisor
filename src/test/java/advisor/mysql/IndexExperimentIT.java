package advisor.mysql;

import advisor.cli.ExperimentReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static advisor.mysql.WorkloadReleaseIT.*;

/** Standalone disposable index lab. No user-provided database, SQL, DDL, mount or admin credential. */
class IndexExperimentIT {
    record Trial(String sql,String rewrite,List<String> indexes){}
    static SortedMap<Integer,Trial> cases(){
        var suite=new TreeMap<Integer,Trial>();
        suite.put(0,new Trial("SELECT id FROM orders WHERE DATE(created_at)='2024-02-29'",
                "SELECT id FROM orders WHERE (created_at >= '2024-02-29' AND created_at < '2024-03-01')",
                List.of("orders.created_at")));
        var keys=List.of("tickets.b","tickets.a","tickets.b","tickets.a","tickets.a","tickets.a",
                "tickets.b tickets.c","tickets.a tickets.b tickets.c","tickets.b_a","tickets.a_c tickets.b_a",
                "covered.b","peers.c tickets.b tickets.c");
        RecursiveCommonIndexIT.aliasControls().forEach((id,sql)->
                suite.put(id,new Trial(sql,null,List.of(keys.get(id-201).split(" ")))));
        suite.put(213,new Trial("SELECT id FROM covered WHERE a=1 AND b=1",null,List.of()));
        return suite;
    }
    static String installSql(String key){
        if(!key.equals("orders.created_at") && !key.matches("(tickets|covered|peers)[.](a|b|c|b_a|a_c)"))
            throw new IllegalArgumentException("Not a fixture key");
        var parts=key.split("[.]");
        String cols=key.equals("orders.created_at")?parts[1]:parts[1].replace('_',',');
        return "CREATE INDEX idx_"+parts[1]+" ON "+parts[0]+"("+cols+")";
    }
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void experiments(String version)throws Exception{
        IndexLabFixture.engine();
        var image=MysqlTestFixture.container(IndexLabFixture.version(version)).withDatabaseName("fixture")
            .withPassword("local-fixture").withImagePullPolicy(img->false);
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        try(image){
            image.start();
            var report=M.createObjectNode().put("version",version).put("jar",jarSha256())
                    .put("writeOverhead","UNKNOWN").put("source","performance_schema.events_statements_history")
                    .put("rounds",8).put("warmup",1).put("scope","SYNTHETIC_ONLY");
            var results=report.putArray("cases");
            String url="jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture";
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var s=admin.createStatement()){
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                seed(s);
                for(var entry:cases().entrySet()){
                    var trial=entry.getValue();
                    var row=results.addObject().put("ordinal",entry.getKey()).put("sql",trial.sql());
                    if(trial.rewrite()!=null)row.put("rewrite",trial.rewrite());
                    if(trial.indexes().isEmpty())row.put("reasonCode","EXISTING_PREFIX_COVERS");
                    var tables=entry.getKey()==0?List.of("orders"):List.of("tickets","peers","covered");
                    Object before=null;String digest=null;
                    for(boolean add:List.of(false,true)){
                        var side=row.putObject(add?"installed":"originalKeys");
                        String hash=cloneData(s,tables);
                        if(digest!=null)assertEquals(digest,hash);
                        digest=hash;side.put("dataSha256",digest);
                        long start=System.nanoTime();
                        if(add)for(String key:trial.indexes())s.execute(installSql(key));
                        if(add && !trial.indexes().isEmpty())side.put("buildWallMs",(System.nanoTime()-start)/1e6);
                        s.execute("ANALYZE TABLE "+String.join(",",tables));
                        inspect(s,side,add?trial.indexes():List.of(),tables.contains("covered"));
                        var queries=trial.rewrite()==null?List.of(trial.sql()):List.of(trial.sql(),trial.rewrite());
                        try(var reader=DriverManager.getConnection(url,"reader","fixture-pass")){
                            Object measured=ExperimentReader.measure(reader,url,queries,side);
                            if(add)assertTrue(before.equals(measured),"result changed across clones");else before=measured;
                        }
                        if(entry.getKey()==213)assertEquals("idx_ab",side.at("/original/plan/0/index").asText());
                        s.execute("DROP TABLE "+String.join(",",tables));
                    }
                    row.put("equalResults",true);
                    for(String sql:List.of("original","rewrite")){
                        var from=row.path("originalKeys").path(sql);var to=row.path("installed").path(sql);
                        if(from.isMissingNode())continue;
                        var delta=row.withObjectProperty("delta").putObject(sql);
                        for(String field:List.of("rowsExaminedMedian","serverMsMedian"))
                            delta.put(field,to.required(field).asDouble()-from.required(field).asDouble());
                        var names=new HashSet<String>();
                        for(String key:trial.indexes())names.add("idx_"+key.substring(key.indexOf('.')+1));
                        boolean used=false;
                        for(var access:to.required("plan"))used|=names.contains(access.path("index").asText());
                        delta.put("selectedNewKey",used);
                    }
                }
            }
            assertEquals(14,results.size());
            var path=Files.createDirectories(Path.of("target","auto-optimize",version));
            M.writerWithDefaultPrettyPrinter().writeValue(path.resolve("index-experiment.json").toFile(),report);
        }
    }
    static void seed(Statement s)throws SQLException{
        s.execute("SET SESSION information_schema_stats_expiry=0");
        s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
        for(String scope:List.of("fixture.*","performance_schema.threads","performance_schema.events_statements_history"))
            s.execute("GRANT SELECT ON "+scope+" TO 'reader'@'%'");
        s.execute("UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME IN ('events_statements_history','events_statements_current')");
        s.execute("CREATE TABLE seed(id INT PRIMARY KEY,a INT,b INT,c INT,label VARCHAR(24)) ENGINE=InnoDB");
        s.execute("INSERT INTO seed WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<1000) "+
                  "SELECT n,IF(n%37=0,NULL,n%251),n%113,n%53,'fixture' FROM seq");
        s.execute("CREATE TABLE dates(id INT PRIMARY KEY,created_at DATETIME(6)) ENGINE=InnoDB");
        s.execute("INSERT INTO dates SELECT a.id+1000*(b.id-1),IF(a.id=1,'2024-02-29','2023-01-01') FROM seed a JOIN seed b ON b.id<=50");
    }
    private static String cloneData(Statement s,List<String> tables)throws Exception{
        var sha=java.security.MessageDigest.getInstance("SHA-256");
        for(String table:tables){
            String seed=table.equals("orders")?"dates":"seed";
            s.execute("CREATE TABLE "+table+" LIKE "+seed);
            s.execute("INSERT INTO "+table+" SELECT * FROM "+seed+(table.equals("peers")?" WHERE id<=100":""));
            if(table.equals("covered"))s.execute("CREATE INDEX idx_ab ON covered(a,b)");
            try(var r=s.executeQuery("SELECT * FROM "+table+" ORDER BY id")){
                int cols=r.getMetaData().getColumnCount(),count=0;
                while(r.next()){
                    count++;
                    for(int i=1;i<=cols;i++)sha.update((r.getString(i)+"\n").getBytes(StandardCharsets.UTF_8));
                }
                assertEquals(table.equals("orders")?50000:table.equals("peers")?100:1000,count);
            }
        }
        return HexFormat.of().formatHex(sha.digest());
    }
    static void inspect(Statement s,ObjectNode side,List<String> expected,boolean covered)throws Exception{
        inspectKeys(s,side,expected,covered);
        var bytes=allocated(s);
        assertNotNull(bytes);side.put("secondaryAllocatedBytes",bytes.longValue());
    }
    static void inspectKeys(Statement s,ObjectNode side,List<String> expected,boolean covered)throws SQLException{
        var actual=new TreeMap<String,String>();
        try(var r=s.executeQuery("SELECT table_name,index_name,GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR '_') "+
            "FROM information_schema.statistics WHERE table_schema='fixture' AND index_name<>'PRIMARY' GROUP BY table_name,index_name")){
            while(r.next())actual.put(r.getString(1)+"."+r.getString(2),r.getString(3));
        }
        var wanted=new TreeMap<String,String>();
        if(covered)wanted.put("covered.idx_ab","a_b");
        for(String key:expected)wanted.put(key.replace(".",".idx_"),key.substring(key.indexOf('.')+1));
        assertEquals(wanted,actual);side.set("secondaryIndexes",M.valueToTree(actual));
    }
    static Long allocated(Statement s)throws SQLException{
        try(var r=s.executeQuery("SELECT IF(COUNT(index_length)=COUNT(*),SUM(index_length),NULL) FROM information_schema.tables WHERE table_schema='fixture' AND table_name IN ('tickets','peers','covered','orders','g_scale')")){
            assertTrue(r.next());
            long bytes=r.getLong(1);
            return r.wasNull()?null:bytes;
        }
    }
}
