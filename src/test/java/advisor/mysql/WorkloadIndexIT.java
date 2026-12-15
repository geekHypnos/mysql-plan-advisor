package advisor.mysql;

import advisor.cli.*;
import java.nio.file.*;
import advisor.core.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.io.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.mysql.WorkloadReleaseIT.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadIndexIT {
    private static final String RUN=UUID.randomUUID().toString();
    private static final Path ROOT=Path.of("target","index-v06");
    private static String sha(Path path)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }
    private static void save(String version,ObjectNode report,StringBuilder text)throws Exception{
        var dir=Files.createDirectories(ROOT.resolve(version).resolve(RUN));
        var path=dir.resolve("report.json");
        var git=new ProcessBuilder("git","rev-parse","HEAD").start();
        assertTrue(git.waitFor(5,java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0,git.exitValue());
        report.put("runId",RUN).put("revision",new String(git.getInputStream().readAllBytes()).strip());
        var inputs=report.putObject("inputs");
        for(String name:List.of("benchmarks/business-sql/auto-optimize/index-v06.tsv",
                "src/test/java/advisor/mysql/IndexExperimentIT.java","src/test/java/advisor/mysql/RecursiveCommonIndexIT.java",
                "src/test/java/advisor/mysql/IndexLabFixture.java","src/test/java/advisor/mysql/IndexWriteCost.java",
                "src/test/java/advisor/mysql/WorkloadIndexIT.java"))
            inputs.put(Path.of(name).getFileName().toString(),sha(Path.of(name)));
        M.writerWithDefaultPrettyPrinter().writeValue(path.toFile(),report);
        Files.writeString(dir.resolve("report.txt"),text);
    }
    @org.junit.jupiter.api.AfterAll static void manifest()throws Exception{
        var index=M.createObjectNode().put("runId",RUN);
        var hashes=index.putObject("sha256");
        for(String v:List.of("8.0.20","8.0.44","8.4.4")){
            var p=ROOT.resolve(v).resolve(RUN).resolve("report.json");
            if(!Files.exists(p))return;
            hashes.put(v,sha(p));
        }
        M.writeValue(ROOT.resolve("manifest.json").toFile(),index);
    }
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44","8.4.4"})
    void matrix(String version)throws Exception{
        IndexLabFixture.engine();
        var image=MysqlTestFixture.container(IndexLabFixture.version(version)).withDatabaseName("fixture")
            .withPassword("local-fixture").withImagePullPolicy(img->false);
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        long start=System.nanoTime();
        try{
            assertTimeoutPreemptively(Duration.ofMinutes(20),()->{
                image.start();
                String url="jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture";
                try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var s=admin.createStatement()){
                    s.setQueryTimeout(60);
                    try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                    IndexExperimentIT.seed(s);
                    s.execute("CREATE TABLE skew(id INT PRIMARY KEY,tenant_id INT,state INT,active INT,amount INT) ENGINE=InnoDB");
                    s.execute("INSERT INTO skew SELECT n+1,IF(n<90000,1,n),n%10,1,n%100 FROM "+
                        "(SELECT a.id-1+1000*(b.id-1) n FROM seed a JOIN seed b ON b.id<=100) AS nums");
                    assertClean(s);
                    s.execute("CREATE TABLE tickets LIKE seed");
                    assertThrows(AssertionError.class,()->assertClean(s));
                    s.execute("DROP TABLE tickets");
                    try(var reader=DriverManager.getConnection(url,"reader","fixture-pass")){
                        assertThrows(IllegalArgumentException.class,()->IndexAdmission.issue(reader,0,"DELETE FROM seed"));
                    }
                    var groups=new LinkedHashMap<List<String>,List<IndexLabFixture>>();
                    for(var f:IndexLabFixture.cases().values())groups.computeIfAbsent(List.copyOf(f.roles().keySet()),k->new ArrayList<>()).add(f);
                    assertEquals(2,groups.get(List.of("tickets.b")).size());
                    var report=M.createObjectNode().put("version",version).put("jar",jarSha256())
                        .put("scope","SYNTHETIC_ONLY").put("writeOverhead","NOT_ASSESSED")
                        .put("source","performance_schema.events_statements_history").put("warmup",1).put("rounds",8);
                    var storage=report.putObject("storage").put("source","information_schema.tables.INDEX_LENGTH")
                        .put("medium","DISPOSABLE_TMPFS").put("unit","allocated bytes");
                    try(var config=s.executeQuery("SELECT @@information_schema_stats_expiry,@@innodb_flush_log_at_trx_commit,@@sync_binlog,@@log_bin,@@innodb_page_size")){
                        assertTrue(config.next());assertEquals(0,config.getInt(1));
                        storage.put("statsExpiry",config.getInt(1)).put("flushAtCommit",config.getInt(2))
                            .put("syncBinlog",config.getInt(3)).put("logBin",config.getBoolean(4)).put("pageBytes",config.getLong(5));
                    }
                    var text=new StringBuilder();
                    for(var group:groups.values())experiment(s,url,group,report,text);
                    IndexWriteCost.run(s,url,report,text);
                    assertClean(s);
                    assertEquals(15,report.path("cases").size());
                    report.put("durationNs",System.nanoTime()-start);
                    save(version,report,text);
                    report.path("cases").forEach(row->assertTrue(row.path("equalResults").asBoolean(),"RESULT_MISMATCH"));
                }
            });
        }finally{assertTimeoutPreemptively(Duration.ofSeconds(60),image::close);}
    }
    static void assertClean(Statement s)throws SQLException{
        var tables=new TreeSet<String>();
        try(var r=s.executeQuery("SHOW TABLES")){while(r.next())tables.add(r.getString(1));}
        assertEquals(Set.of("seed","dates","skew"),tables);
    }
    static String cloneData(Statement s,List<String> tables)throws Exception{
        var sha=MessageDigest.getInstance("SHA-256");
        try(var out=new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),sha))){
            for(String table:tables){
                String seed=switch(table){case "orders"->"dates";case "g_scale"->"skew";default->"seed";};
                s.execute("CREATE TABLE "+table+" LIKE "+seed);
                s.execute("INSERT INTO "+table+" SELECT * FROM "+seed+(table.equals("peers")?" WHERE id<=100":""));
                if(table.equals("covered"))s.execute("CREATE INDEX idx_ab ON covered(a,b)");
                try(var r=s.executeQuery("SHOW CREATE TABLE "+table)){assertTrue(r.next());out.writeUTF(r.getString(2));}
                try(var r=s.executeQuery("SELECT * FROM "+table+" ORDER BY id")){
                    var md=r.getMetaData();
                    int cols=md.getColumnCount(),count=0;
                    out.writeInt(cols);
                    for(int i=1;i<=cols;i++)out.writeUTF(md.getColumnTypeName(i));
                    while(r.next()){
                        count++;
                        for(int i=1;i<=cols;i++){
                            byte[] bytes=r.getBytes(i);
                            out.writeInt(bytes==null?-1:bytes.length);
                            if(bytes!=null)out.write(bytes);
                        }
                    }
                    out.writeInt(count);
                    assertEquals(switch(table){case "orders"->50000;case "peers"->100;case "g_scale"->100000;default->1000;},count);
                }
            }
        }
        return HexFormat.of().formatHex(sha.digest());
    }
    static void verify(Connection reader,IndexLabFixture f,OptimizationCandidates.Choice choice)throws Exception{
        var keys=IndexAdmission.proposals(reader,f.id(),choice==null?f.sql():choice.sql());
        var actual=new ArrayList<String>();
        for(var k:keys){
            assertTrue(k.prefixLengths().isEmpty());
            String key=k.table()+"."+String.join("_",k.columns());
            actual.add(key);
        }
        assertNull(f.reject(actual),"case "+f.id()+" "+keys);
        for(int i=0;i<keys.size();i++){
            String key=actual.get(i);
            var cols=key.split("[.]")[1];
            assertEquals(key.equals("orders.created_at")||key.equals("g_scale.tenant_id")?List.of(cols):List.of(cols.split("_")),keys.get(i).columns());
            assertEquals(List.of(new IndexCandidate.Source(0,f.roles().get(key))),keys.get(i).sources(),"case "+f.id());
        }
    }
    static void experiment(Statement s,String url,List<IndexLabFixture> group,ObjectNode report,StringBuilder text)throws Exception{
        var first=group.getFirst();
        var keys=List.copyOf(first.roles().keySet());
        var batch=report.withArray("groups").addObject().put("id",first.id()).put("seed",first.seed());
        batch.set("keys",M.valueToTree(keys));
        var frozen=new HashMap<Integer,OptimizationCandidates.Choice>();
        var baseline=new HashMap<Integer,Object>();
        var cases=new TreeMap<Integer,ObjectNode>();
        var mismatch=new HashSet<Integer>();
        for(var f:group){
            assertEquals(first.tables(),f.tables());
            var row=report.withArray("cases").addObject().put("id",f.id()).put("group",first.id()).put("sql",f.sql());
            row.set("roles",M.valueToTree(f.roles()));
            if(keys.size()>1)row.put("indexScope","BUNDLE_ONLY");
            if(f.cells().equals("AC"))row.put("missingBD","NO_SAFE_REWRITE");
            if(f.cells().equals("A"))row.put("missingBCD","EXISTING_PREFIX_COVERS");
            cases.put(f.id(),row);
        }
        String digest=null;
        for(int order=0;order<2;order++){
            var states=batch.withArray("orders").addArray();
            for(var row:cases.values())row.withArray("orders").addObject();
            var sequence=keys.isEmpty()?List.of(false):order==0?List.of(false,true):List.of(true,false);
            for(boolean installed:sequence){
                assertClean(s);
                String hash=cloneData(s,first.tables());
                if(digest!=null)assertEquals(digest,hash);
                digest=hash;
                var side=states.addObject().put("dataSha256",digest).put("state",installed?"K1":"K0");
                IndexExperimentIT.inspectKeys(s,side,List.of(),first.tables().contains("covered"));
                var builds=side.putArray("builds");
                if(installed){
                    assertEquals(group.size(),frozen.size());
                    for(String key:keys){
                        String ddl=IndexLabFixture.install(key);
                        long start=System.nanoTime();
                        s.execute(ddl);
                        builds.addObject().put("definition",key).put("wallMs",(System.nanoTime()-start)/1e6);
                    }
                }
                assertEquals(installed?keys.size():0,builds.size());
                s.execute("ANALYZE TABLE "+String.join(",",first.tables()));
                IndexExperimentIT.inspectKeys(s,side,installed?keys:List.of(),first.tables().contains("covered"));
                IndexLabFixture.storage(s,side);
                for(var f:group)try(var reader=DriverManager.getConnection(url,"reader","fixture-pass")){
                    var row=cases.get(f.id());
                    var measured=M.createObjectNode();
                    Object rows=ExperimentReader.measure(reader,url,()->{
                        var choice=IndexAdmission.issue(reader,f.id(),f.sql());
                        if(!installed)verify(reader,f,choice);
                        if(!frozen.containsKey(f.id()))frozen.put(f.id(),choice);
                        else assertEquals(frozen.get(f.id()),choice,"UNSAFE_REWRITE");
                        if(choice==null)return List.of(f.sql());
                        row.put("rewrite",choice.sql()).set("edits",M.valueToTree(choice.edits()));
                        return List.of(f.sql(),choice.sql());
                    },measured,f::selected);
                    var cells=(ObjectNode)row.path("orders").get(order);
                    cells.set(installed?"C":"A",measured.required("original"));
                    if(measured.has("rewrite"))cells.set(installed?"D":"B",measured.get("rewrite"));
                    cells.set(installed?"K1Order":"K0Order",measured.required("order"));
                    if(f.id()==213)assertEquals("idx_ab",cells.at("/A/plan/0/index").asText());
                    baseline.putIfAbsent(f.id(),rows);
                    if(measured.path("resultMismatch").asBoolean()||!baseline.get(f.id()).equals(rows))mismatch.add(f.id());
                }
                s.execute("DROP TABLE "+String.join(",",first.tables()));
            }
            var space=keys.isEmpty()?M.createObjectNode().put("status","NO_NEW_KEY"):
                IndexLabFixture.space((ObjectNode)states.get(0),(ObjectNode)states.get(1));
            batch.withArray("space").add(space);
            text.append("键组 ").append(first.id()).append(" 轮次 ").append(order+1)
                .append(" 二级索引分配变化 ").append(space.path("deltaBytes").asText(space.path("status").asText()));
            for(var state:states)for(var build:state.path("builds"))
                text.append(" | ").append(build.path("definition").asText()).append(" 建键 ms ").append(build.path("wallMs").asText());
            text.append(System.lineSeparator());
        }
        for(var f:group){
            var row=cases.get(f.id());
            var orders=row.path("orders");
            boolean equal=!mismatch.contains(f.id());
            row.put("equalResults",equal);
            var verdict=IndexMatrix.evaluate(f.cells(),List.of((ObjectNode)orders.get(0),(ObjectNode)orders.get(1)),equal);
            row.set("decision",verdict);
            text.append(f.id()).append(" ").append(IndexMatrix.text(verdict)).append(System.lineSeparator());
            ExperimentReader.expectedResult(f.id(),baseline.get(f.id()));
        }
    }
}
