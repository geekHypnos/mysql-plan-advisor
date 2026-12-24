package advisor.mysql;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Explicit workload rewrite, with independent SELECT-only execution on a disposable fixture. */
class MetadataRewriteParityIT {
    static final String DB="soarrewritefixture";
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void packagedMetadata(String version)throws Exception{
        var m=WorkloadReleaseIT.M;
        var image=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("fixture-local");
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        try(image){
            image.start();
            var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","metadata-rewrite",version)),"run-");
            var report=m.createObjectNode().put("mysql",version).put("fixture","synthetic; stable read-only fixture");
            report.put("jarSha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(Files.readAllBytes(Path.of("target/mysql-plan-advisor-0.1-SNAPSHOT.jar")))));
            var evidence=report.putArray("cases");
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var st=admin.createStatement()){
                try(var rs=st.executeQuery("SELECT VERSION()")){assertTrue(rs.next());assertEquals(version,rs.getString(1));}
                st.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
                SoarRewriteFixtureIT.prepare(st);
                for(String table:List.of("threads","events_statements_history"))
                    st.execute("GRANT SELECT ON performance_schema."+table+" TO 'reader'@'%'");
                st.execute("UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME IN ('events_statements_current','events_statements_history')");
                st.execute("CREATE TABLE "+DB+".tbl(col INT NULL) ENGINE=InnoDB");
                st.execute("INSERT INTO "+DB+".tbl VALUES (NULL),(1),(2)");
                st.execute("CREATE TABLE "+DB+".nullable_rows(id INT NOT NULL,k INT NULL)");
                st.execute("INSERT INTO "+DB+".nullable_rows VALUES(1,NULL),(1,NULL),(2,2)");
                String hidden=version.equals("8.0.44")?"hidden INT DEFAULT 9 INVISIBLE,":"";
                st.execute("CREATE TABLE "+DB+".write_target(id INT PRIMARY KEY,"+hidden+"v INT) ENGINE=InnoDB");
                st.execute("INSERT INTO "+DB+".write_target(id,v) VALUES(1,77)");
                st.execute("CREATE TABLE "+DB+".write_source(id INT PRIMARY KEY,v INT) ENGINE=InnoDB");
                st.execute("INSERT INTO "+DB+".write_source VALUES(1,20),(2,NULL)");
                st.execute("CREATE TABLE "+DB+".derived_target(id INT PRIMARY KEY,v INT,d INT AS (v*2) STORED) ENGINE=InnoDB");
            }
            String url="jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/"+DB;
            var fixtures=m.readTree(Path.of("src/test/resources/fixtures/soar-metadata-12.json").toFile());
            var groups=new LinkedHashMap<String,List<JsonNode>>();
            for(var f:fixtures)groups.computeIfAbsent(f.path("rule").asText(),unused->new ArrayList<>()).add(f);
            var lifecycle=report.putArray("metadataLifecycle");
            var controls=report.putArray("independentControls");
            for(var ctrl:List.of(
                    new String[]{"901","countstar","SELECT COUNT(id) AS n FROM nullable_rows","SELECT COUNT(*) AS n FROM nullable_rows"},
                    new String[]{"902","countstar","SELECT COUNT(k) AS n FROM nullable_rows","SELECT COUNT(*) AS n FROM nullable_rows"},
                    new String[]{"903","distinctstar","SELECT DISTINCT * FROM nullable_rows","SELECT * FROM nullable_rows"})){
                var f=m.createObjectNode().put("line",Integer.parseInt(ctrl[0])).put("rule",ctrl[1]).put("sql",ctrl[2]).put("contrast",ctrl[3]);
                groups.get(ctrl[1]).add(f);
            }
            var localRoutes=report.putArray("localMetadataRoutes");
            var writeChain=report.putArray("writeProjectionRoutes");
            var countRoutes=report.putArray("countBlockRoutes");
            var selectChains=report.putArray("selectProjectionRoutes");
            var selectReads=report.putObject("selectProjectionReads");
            String distinctChain="distinctstar,star2columns", countChain="countstar,star2columns",
                    allChain="countstar,distinctstar,star2columns";
            String counted="SELECT x.*, COUNT(y.id) AS n FROM write_source x ";
            String outer=counted+"LEFT JOIN write_target y ON x.id=y.id ";
            String left=" FROM nullable_rows l LEFT JOIN write_target r ON l.id=r.id";
            String countGroup="countstar-blocks";
            String combined="insertcolumns,star2columns";
            for(var route:List.of(
                    new String[]{"904","sub2join","SELECT DISTINCT o.id FROM nullable_rows o WHERE o.id IN (SELECT i.id FROM nullable_rows i)"},
                    new String[]{"905","star2columns","SELECT DISTINCT x.* FROM nullable_rows x JOIN nullable_rows y ON x.id=y.id"},
                    new String[]{"906","countstar","SELECT COUNT(k) AS n FROM nullable_rows WHERE k IS NOT NULL"},
                    new String[]{"907","insertcolumns","INSERT INTO nullable_rows VALUES (4,NULL),(5,5)"},
                    new String[]{"908","insertcolumns","REPLACE INTO nullable_rows SELECT x.* FROM nullable_rows x"},
                    new String[]{"909","insertcolumns","INSERT INTO write_target VALUES (2,NULL),(3,30)"},
                    new String[]{"910","insertcolumns","REPLACE INTO write_target SELECT id,v FROM write_source"},
                    new String[]{"911","insertcolumns","INSERT INTO derived_target VALUES (1,7,DEFAULT),(2,NULL,DEFAULT)"},
                    new String[]{"912","insertcolumns","INSERT INTO derived_target VALUES (1,7)"},
                    new String[]{"913","insertcolumns","REPLACE INTO write_target SELECT 1,20 UNION ALL SELECT 2,NULL"},
                    new String[]{"914",combined,"REPLACE INTO write_target SELECT w.* FROM write_source w WHERE w.id=1 UNION ALL SELECT 2,NULL"},
                    new String[]{"915",combined,"INSERT INTO write_target SELECT w.* FROM write_source w WHERE w.id=2"},
                    new String[]{"916",combined,"INSERT INTO derived_target SELECT * FROM write_source"},
                    new String[]{"917",combined,"REPLACE INTO write_target(id,v) SELECT * FROM write_source"},
                    new String[]{"918",countGroup,"SELECT COUNT(l.id) AS n, COUNT(r.id) AS matched"+left},
                    new String[]{"919",countGroup,"SELECT COUNT(r.id) AS n"+left+" WHERE r.id IS NOT NULL"},
                    new String[]{"920",countGroup,"SELECT COUNT(x.k) AS n FROM nullable_rows x WHERE x.k IS NOT NULL "+
                        "UNION ALL SELECT COUNT(x.k) AS n FROM nullable_rows x WHERE x.k IS NULL"},
                    new String[]{"921",countGroup,"SELECT COUNT(r.id) FROM write_target l RIGHT JOIN nullable_rows r ON l.id=r.id"},
                    new String[]{"922",countGroup,"SELECT COUNT(r.id) AS n"+left+" AND r.id IS NOT NULL"},
                    new String[]{"923",distinctChain,"SELECT DISTINCT x.* FROM write_source x"},
                    new String[]{"924",distinctChain,"SELECT DISTINCT x.* FROM nullable_rows x"},
                    new String[]{"925",countChain,counted+"JOIN nullable_rows y ON x.id=y.id GROUP BY x.id"},
                    new String[]{"926",countChain,outer+"GROUP BY x.id"},
                    new String[]{"927",countChain,"SELECT COUNT(x.id) AS n FROM write_source x"},
                    new String[]{"928",distinctChain,"SELECT DISTINCT `x`.`id`, `x`.`v` FROM write_source x"},
                    new String[]{"929",allChain,outer+"WHERE y.id IS NOT NULL GROUP BY x.id"})){
                groups.computeIfAbsent(route[1],unused->new ArrayList<>()).add(m.createObjectNode()
                        .put("line",Integer.parseInt(route[0])).put("rule",route[1]).put("sql",route[2]).put("localRoute",true));
            }
            try(var reader=DriverManager.getConnection(url,"reader","fixture-pass");var st=reader.createStatement()){
                try(var rs=st.executeQuery("SELECT @@session.sql_mode,@@character_set_connection,@@collation_connection")){
                    assertTrue(rs.next());report.put("sqlMode",rs.getString(1)).put("connectionCharset",rs.getString(2)).put("connectionCollation",rs.getString(3));
                }
                reader.setAutoCommit(false);st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
                for(var group:groups.entrySet()){
                    String rule=group.getKey();
                    var digest=m.createObjectNode();var classes=digest.putArray("classes");
                    var profile=m.createObjectNode().put("url",url).put("user","reader").put("sourceSchema","fixture");
                    var samples=profile.putObject("samples");
                    for(var f:group.getValue()){
                        String key=f.path("line").asText(), sql=f.path("sql").asText();
                        WorkloadReleaseIT.add(classes,key,"fixture "+key,"1",1,sql);
                        samples.putObject(key).put("schema","fixture").put("sha256",HexFormat.of().formatHex(
                                MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
                    }
                    var in=dir.resolve(rule+"-digest.json");var cfg=dir.resolve(rule+"-profile.json");
                    var pub=dir.resolve(rule+"-public.json");var priv=dir.resolve(rule+"-private.json");
                    m.writeValue(in.toFile(),digest);m.writeValue(cfg.toFile(),profile);
                    boolean projection=rule.equals(combined),counts=rule.equals(countGroup);
                    boolean selectChain=Set.of(distinctChain,countChain,allChain).contains(rule);
                    if(projection||counts||selectChain)try(var admin=DriverManager.getConnection(url,"root",image.getPassword());var log=admin.createStatement()){
                        log.execute("SET GLOBAL log_output='TABLE'");
                        log.execute("TRUNCATE TABLE mysql.general_log");
                        log.execute("SET GLOBAL general_log=ON");
                    }
                    runWorkload(dir,in,cfg,pub,priv,counts?"countstar":rule);
                    if(projection||counts||selectChain)try(var admin=DriverManager.getConnection(url,"root",image.getPassword());var log=admin.createStatement()){
                        log.execute("SET GLOBAL general_log=OFF");
                        int definitions=0,shapes=0;
                        try(var rs=log.executeQuery("SELECT argument FROM mysql.general_log WHERE command_type IN ('Query','Prepare','Execute') AND user_host LIKE 'reader%'")){
                            while(rs.next()){
                                String q=rs.getString(1).strip().toUpperCase(Locale.ROOT);
                                assertFalse(q.startsWith("INSERT")||q.startsWith("REPLACE")||q.startsWith("EXPLAIN")||q.contains("UNION ALL"));
                                if(selectChain){
                                    assertFalse(q.contains(" JOIN ")||q.contains(" GROUP BY "));
                                    if(q.contains("WRITE_SOURCE")||q.contains("WRITE_TARGET")||q.contains("NULLABLE_ROWS")){
                                        if(q.startsWith("SHOW CREATE TABLE "))definitions++;
                                        else{assertTrue(q.matches("SELECT ([*]|`ID`) FROM `(WRITE_SOURCE|WRITE_TARGET|NULLABLE_ROWS)` LIMIT 0"));shapes++;}
                                    }
                                    continue;
                                }
                                if(counts){
                                    assertFalse(q.contains(" JOIN "));
                                    if(q.contains("NULLABLE_ROWS")||q.contains("WRITE_TARGET")){
                                        if(q.startsWith("SHOW CREATE TABLE "))definitions++;
                                        else{assertTrue(q.startsWith("SELECT ")&&q.endsWith(" LIMIT 0"));shapes++;}
                                    }
                                    continue;
                                }
                                if(q.contains("WRITE_SOURCE")||q.contains("WRITE_TARGET")||q.contains("DERIVED_TARGET")){
                                    if(q.startsWith("SHOW CREATE TABLE "))definitions++;
                                    else{assertTrue(q.matches("SELECT [*] FROM `(WRITE_SOURCE|WRITE_TARGET|DERIVED_TARGET)` LIMIT 0"));shapes++;}
                                }
                            }
                        }
                        ObjectNode reads;
                        if(selectChain){
                            assertEquals(rule.equals(distinctChain)?3:rule.equals(countChain)?5:2,definitions,rule);
                            assertEquals(rule.equals(distinctChain)?3:rule.equals(countChain)?4:2,shapes,rule);
                            reads=selectReads.putObject(rule);
                        }else{
                            assertEquals(counts?7:8,definitions);assertEquals(counts?5:7,shapes);
                            reads=report.putObject(counts?"countBlockReads":"writeProjectionReads");
                        }
                        reads.put("definitions",definitions).put("zeroRowProbes",shapes)
                                .put("sampleExecutions",0).put("explains",0);
                    }
                    var publicItems=new HashMap<String,JsonNode>();
                    for(var it:m.readTree(pub.toFile()).path("items")){
                        assertFalse(it.has("_private"));publicItems.put(it.path("checksum").asText(),it);
                    }
                    var items=new HashMap<String,JsonNode>();for(var it:m.readTree(priv.toFile()).path("items"))items.put(it.path("checksum").asText(),it);
                    for(var f:group.getValue()){
                        int line=f.path("line").asInt();var it=items.get(""+line);assertNotNull(it);
                        if(f.path("localRoute").asBoolean()){
                            var pubItem=publicItems.get(""+line);assertNotNull(pubItem);
                            assertEquals(it.at("/rewriteSteps/0/locations"),pubItem.at("/rewriteSteps/0/locations"));
                            assertEquals(it.path("verification"),pubItem.path("verification"));
                            if(selectChain){
                                assertEquals(it.path("rewriteSteps"),pubItem.path("rewriteSteps"));
                                checkSelectChain(reader,selectChains,line,f.path("sql").asText(),it);
                            }else if(counts){
                                assertEquals(it.path("rewriteSteps"),pubItem.path("rewriteSteps"));
                                checkCountBlocks(reader,countRoutes,line,f.path("sql").asText(),it);
                            }else if(line>=909){
                                try(var fixture=DriverManager.getConnection(url,"root",image.getPassword())){
                                    assertEquals(it.path("rewriteSteps"),pubItem.path("rewriteSteps"));
                                    checkWriteEffects(fixture,projection?writeChain:localRoutes,line,f.get("sql").asText(),it,version.equals("8.0.44"));
                                }
                            }else {
                                checkLocalRoute(reader,localRoutes,line,rule,f.path("sql").asText(),it);
                                if(line<=907)checkLifecycle(dir,url,lifecycle,line,rule,f.path("sql").asText(),it);
                            }
                            continue;
                        }
                        var row=(f.has("contrast")?controls:evidence).addObject().put("line",line).put("rule",rule);
                        var b=rows(reader,f.path("sql").asText());var u=rows(reader,f.path(f.has("contrast")?"contrast":"fixed").asText());
                        row.put("originalErrno",b.err).put(f.has("contrast")?"contrastErrno":"fixedErrno",u.err).put("diagnosis",it.at("/diagnosis/reasonCode").asText())
                            .put("verification",it.at("/verification/reasonCode").asText());
                        if(f.has("contrast")){
                            assertEquals(0,b.err);assertEquals(0,u.err);var v=it.at("/_private/rewriteVersions");
                            var step=it.at("/rewriteSteps/0");assertEquals(rule,step.path("rule").asText());
                            assertEquals("REWRITE_METADATA_ONLY",it.at("/verification/reasonCode").asText());
                            if(line==901){
                                assertFalse(v.isEmpty());check(b,rows(reader,v.get(0).asText()),false);check(b,u,false);
                                row.put("outcome","PROVEN_NON_NULL_CANDIDATE").put("count",((Number)b.data.getFirst().getFirst()).intValue());
                            }else{
                                assertTrue(v.isMissingNode()||v.isEmpty());assertEquals("RULE_PRECONDITION_NOT_MET",step.path("reasonCode").asText());
                                assertTrue(step.path("explanation").asText().contains(line==902?"非空":"唯一键"));
                                row.put("outcome","CORRECTLY_WITHHELD_NON_EQUIVALENT_CANDIDATE").put("publicReason",step.path("explanation").asText());
                                int original=line==902?((Number)b.data.getFirst().getFirst()).intValue():b.data.size();
                                int contrast=line==902?((Number)u.data.getFirst().getFirst()).intValue():u.data.size();
                                assertEquals(line==902?1:2,original);assertEquals(3,contrast);
                                row.put("originalCount",original).put("contrastCount",contrast);
                            }
                            continue;
                        }
                        if(line==329||line==333){
                            assertEquals(line==329?"AGGREGATE_GROUP_ORDINAL":"UNRESOLVED_COUNT_QUALIFIER",it.at("/rewrite/reasonCode").asText());
                            assertEquals(line==329?1056:1054,b.err);assertEquals(line==329?1056:1064,u.err);
                            assertTrue(it.at("/_private/candidateSql").isMissingNode()||it.at("/_private/candidateSql").isEmpty());
                            row.put("outcome","ORIGINAL_REJECTED_NO_EQUIVALENCE");continue;
                        }
                        assertEquals(0,b.err);assertEquals(0,u.err);boolean ordered=rule.equals("having");
                        check(b,u,ordered);row.put("fixedVsOriginal","SAME_LABELS_TYPES_AND_ROWS").put("rows",b.data.size());
                        var versions=it.at("/_private/rewriteVersions");
                        assertFalse(versions.isMissingNode()||versions.isEmpty(),()->line+": "+it.path("verification")+" "+it.path("rewriteSteps"));
                        String candidate=versions.get(versions.size()-1).asText();check(b,rows(reader,candidate),ordered);
                        if(rule.equals("or2in")){
                            var measurement=it.path("measurement");
                            assertTrue(measurement.path("equalResults").asBoolean(),it::toString);
                            assertEquals(b.data.size(),measurement.path("resultRows").asInt());
                            assertEquals(8,measurement.path("measuredPairs").asInt());
                            row.put("counterSource",measurement.path("counterSource").asText()).put("measuredPairs",8);
                            for(String side:List.of("before","after")){
                                var sideReport=measurement.path(side);var summary=row.putObject(side);
                                assertTrue(it.at("/_private/"+side+"FullPlan/query_block").isObject());assertEquals(8,sideReport.path("rounds").size());
                                summary.set("accessPlan",sideReport.path("accessPlan"));
                                assertTrue(summary.at("/accessPlan/0/path").isTextual());
                                for(String metric:List.of("rowsExaminedMedian","serverMsMedian"))summary.set(metric,sideReport.path(metric));
                                if(sideReport.path("rowsExaminedMedian").isNumber()){
                                    String tested=side.equals("before")?f.path("sql").asText():candidate;
                                    tested=tested.strip().replaceFirst(";\\s*$","").strip();
                                    check(b,rows(reader,tested),false);
                                    try(var counters=st.executeQuery("SELECT SQL_TEXT,ROWS_EXAMINED,TIMER_WAIT FROM performance_schema.events_statements_history WHERE THREAD_ID=(SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID()) ORDER BY EVENT_ID DESC LIMIT 1")){
                                        assertTrue(counters.next());assertEquals(tested,counters.getString(1));
                                        assertEquals(counters.getDouble(2),sideReport.path("rowsExaminedMedian").asDouble());
                                        assertFalse(counters.wasNull());assertTrue(counters.getLong(3)>0);
                                    }
                                }else{
                                    assertEquals("8.0.20",version);
                                    var reason=sideReport.path("rounds").get(0).path("reasonCode").asText();
                                    assertFalse(reason.isBlank());summary.put("unavailableReason",reason);
                                }
                            }
                        }
                        row.put("candidate",candidate).put("outcome","SAME_LABELS_TYPES_AND_ROWS").put("ordered",ordered);
                    }
                }
                reader.rollback();
            }
            assertEquals(4,lifecycle.size());
            assertEquals(7,selectChains.size());assertEquals(3,selectReads.size());
            assertEquals(5,countRoutes.size());assertEquals(4,writeChain.size());
            assertEquals(10,localRoutes.size());assertEquals(12,evidence.size());assertEquals(3,controls.size());m.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("evidence.json").toFile(),report);
        }
    }
    private static void runWorkload(Path dir,Path in,Path cfg,Path pub,Path priv,String rule)throws Exception{
        runWorkload(dir,in,cfg,pub,priv,rule,"target/mysql-plan-advisor-0.1-SNAPSHOT.jar");
    }
    static void runWorkload(Path dir,Path in,Path cfg,Path pub,Path priv,String rule,String jar)throws Exception{
        var args=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-jar",jar,"workload","--digest",in.toString(),
                "--target-profile",cfg.toString(),"--mode","or2in".equals(rule)?"compare":"analyze",
                "--isolated-readonly","--password-stdin","--include-sql","--private-report",priv.toString(),"--format","json"));
        if(rule!=null)args.addAll(List.of("--soar-rewrite",rule));
        var cmd=new ProcessBuilder(args).redirectOutput(pub.toFile()).redirectError(dir.resolve(pub.getFileName()+".stderr").toFile()).start();
        try{
            try(var os=cmd.getOutputStream()){os.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
            assertTrue(cmd.waitFor(100,TimeUnit.SECONDS));assertEquals(0,cmd.exitValue(),dir::toString);
        }finally{if(cmd.isAlive())cmd.destroyForcibly();}
    }
    private static void checkLifecycle(Path dir,String url,ArrayNode evidence,int line,String rule,String sql,JsonNode first)throws Exception{
        var m=WorkloadReleaseIT.M;
        var entry=evidence.addObject().put("line",line).put("rule",rule)
                .put("first",first.at("/rewriteSteps/0/reasonCode").asText());
        var control=switch(rule){
            case "insertcolumns" -> "INSERT INTO nullable_rows(id,k) VALUES (7,8)";
            case "countstar" -> "SELECT COUNT(k) AS n FROM nullable_rows";
            default -> "SELECT id FROM nullable_rows";
        };
        String candidate=first.at("/_private/rewriteVersions/0").asText();
        assertFalse(candidate.isBlank());
        for(boolean enabled:List.of(false,true)){
            var run=Files.createTempDirectory(dir,rule+"-");
            var digest=m.createObjectNode();var classes=digest.putArray("classes");
            var profile=m.createObjectNode().put("url",url).put("user","reader").put("sourceSchema","fixture");
            var samples=profile.putObject("samples");
            var inputs=enabled?Map.of("A1",candidate,"A2",control):Map.of("A0",sql);
            for(var sample:inputs.entrySet()){
                WorkloadReleaseIT.add(classes,sample.getKey(),"fixture "+sample.getKey(),"1",1,sample.getValue());
                samples.putObject(sample.getKey()).put("schema","fixture").put("sha256",HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(sample.getValue().getBytes(StandardCharsets.UTF_8))));
            }
            var in=run.resolve("digest.json");var cfg=run.resolve("profile.json");
            var pub=run.resolve("public.json");var priv=run.resolve("private.json");
            m.writeValue(in.toFile(),digest);m.writeValue(cfg.toFile(),profile);
            runWorkload(run,in,cfg,pub,priv,enabled?rule:null);
            var publicItems=m.readTree(pub.toFile()).required("items");
            var items=m.readTree(priv.toFile()).required("items");
            assertEquals(inputs.size(),items.size());assertEquals(items.size(),publicItems.size());
            var remaining=new HashSet<>(inputs.keySet());
            for(int i=0;i<items.size();i++){
                var item=items.get(i);var visible=publicItems.get(i);
                String key=item.required("checksum").asText();
                assertTrue(remaining.remove(key));assertEquals(key,visible.required("checksum").asText());
                assertFalse(visible.has("_private"));assertFalse(item.has("measurement"));
                assertTrue(item.at("/_private/rewriteVersions").isEmpty(),item::toString);
                assertEquals(item.path("rewriteSteps"),visible.path("rewriteSteps"));
                if(!enabled){
                    assertTrue(item.path("rewriteSteps").isEmpty(),item::toString);
                    entry.put("disabledSteps",0);
                }else if(item.path("rewriteSteps").isEmpty()){
                    // A generated derived-table JOIN may not pass the online admission guard.
                    String reason=visible.at("/verification/reasonCode").asText();
                    assertEquals("NOT_ATTEMPTED",visible.at("/verification/status").asText());
                    assertEquals("UNSUPPORTED_ONLINE_SHAPE",reason);
                    assertTrue(key.equals("A1") || rule.equals("insertcolumns"));
                    // Check the same rule's AST preparation separately. A blocked
                    // online admission alone does not prove the rule is exhausted.
                    var selected=switch(rule){
                        case "star2columns" -> advisor.core.StatementRewriteSequence.Rule.STAR_TO_COLUMNS;
                        case "insertcolumns" -> advisor.core.StatementRewriteSequence.Rule.INSERT_COLUMNS;
                        case "sub2join" -> advisor.core.StatementRewriteSequence.Rule.SUB_TO_JOIN;
                        default -> throw new AssertionError(rule);
                    };
                    var sdk=new advisor.core.MysqlAdvisor();
                    assertThrows(IllegalArgumentException.class,()->sdk.prepareLocalRewriteMetadata(inputs.get(key),selected));
                    entry.put(key.equals("A1")?"secondPreparation":"controlPreparation","REJECTED_BEFORE_JDBC");
                    entry.put(key.equals("A1")?"second":"control","ADMISSION:"+reason);
                }else{
                    assertEquals(rule,item.at("/rewriteSteps/0/rule").asText(),item::toString);
                    String reason=item.at("/rewriteSteps/0/reasonCode").asText();
                    assertEquals("RULE_PRECONDITION_NOT_MET",reason);
                    assertTrue(key.equals("A1")?rule.equals("countstar"):!rule.equals("insertcolumns"));
                    entry.put(key.equals("A1")?"second":"control",reason);
                }
            }
        }
    }
    private static void checkSelectChain(Connection reader,ArrayNode evidence,int line,String sql,JsonNode item)throws Exception{
        assertEquals("REWRITE_METADATA_ONLY",item.at("/verification/reasonCode").asText(),item::toString);
        assertFalse(item.has("measurement")||item.has("originalPlan"));
        var steps=item.required("rewriteSteps");
        var versions=item.at("/_private/rewriteVersions");
        boolean distinct=line==923||line==924||line==928;
        assertEquals(line==929?List.of("star2columns","distinctstar","countstar"):
                List.of("star2columns",distinct?"distinctstar":"countstar"),steps.findValuesAsText("rule"));
        var expected=new ArrayList<String>();
        String expanded=sql.replace("x.*",line==924?"`x`.`id`, `x`.`k`":"`x`.`id`, `x`.`v`");
        if(!expanded.equals(sql))expected.add(expanded);
        if(line!=924 && line!=926)
            expected.add(distinct?expanded.replace("DISTINCT",""):expanded.replace(line==927?"COUNT(x.id)":"COUNT(y.id)","COUNT(*)"));
        assertEquals(WorkloadReleaseIT.M.valueToTree(expected),versions);
        int version=0;
        for(var step:steps){
            assertEquals(version,step.required("inputVersion").intValue());
            assertEquals(version==0?"example.query":"/rewriteVersions/"+(version-1),step.required("inputSource").asText());
            if(step.has("outputVersion")){
                assertEquals("CANDIDATE_GENERATED",step.required("reasonCode").asText());
                assertEquals(++version,step.required("outputVersion").intValue());
            }else{
                assertEquals("RULE_PRECONDITION_NOT_MET",step.required("reasonCode").asText());
                assertFalse(step.required("explanation").asText().isBlank());
            }
        }
        assertEquals(expected.size(),version);
        var original=rows(reader,sql);assertEquals(0,original.err());
        for(String candidate:expected)check(original,rows(reader,candidate),false);
        var row=evidence.addObject().put("line",line).put("original",sql).put("verification","REWRITE_METADATA_ONLY")
                .put("outcome","SAME_LABELS_TYPES_AND_ROWS");
        row.set("steps",steps);row.set("versions",versions);
        row.set("labels",WorkloadReleaseIT.M.valueToTree(original.labels()));row.set("rows",WorkloadReleaseIT.M.valueToTree(original.data()));
        if(line==924 || line==926){
            String unsafe=line==924?expanded.replace("DISTINCT",""):expanded.replace("COUNT(y.id)","COUNT(*)");
            var contrast=rows(reader,unsafe);assertEquals(0,contrast.err());
            assertNotEquals(original.data(),contrast.data());
            row.set("unsafeRows",WorkloadReleaseIT.M.valueToTree(contrast.data()));
        }
    }
    private static void checkCountBlocks(Connection reader,ArrayNode evidence,int line,String sql,JsonNode item)throws Exception{
        var original=rows(reader,sql);assertEquals(0,original.err());
        var versions=item.at("/_private/rewriteVersions");
        assertFalse(item.has("measurement"));
        var step=item.at("/rewriteSteps/0");
        assertEquals("countstar",step.path("rule").asText(),item::toString);
        var row=evidence.addObject().put("line",line).put("rule","countstar").put("original",sql);
        row.set("labels",WorkloadReleaseIT.M.valueToTree(original.labels()));
        row.set("rows",WorkloadReleaseIT.M.valueToTree(original.data()));
        row.set("step",step);
        if(line==922){
            assertTrue(versions.isMissingNode()||versions.isEmpty());
            assertEquals("RULE_PRECONDITION_NOT_MET",step.path("reasonCode").asText());
            assertTrue(step.path("explanation").asText().contains("外连接"));
            var unsafe=rows(reader,sql.replace("COUNT(r.id)","COUNT(*)"));
            assertEquals(0,unsafe.err());assertEquals(List.of(List.of(2L)),original.data());assertEquals(List.of(List.of(3L)),unsafe.data());
            row.put("outcome","OUTER_NULL_EXTENSION_REFUSED").put("unsafeCount",3);return;
        }
        assertEquals("REWRITE_METADATA_ONLY",item.at("/verification/reasonCode").asText());
        assertEquals(1,versions.size());assertEquals("CANDIDATE_GENERATED",step.path("reasonCode").asText());
        String expected=switch(line){
            case 918 -> sql.replace("COUNT(l.id)","COUNT(*)");
            case 919 -> sql.replace("COUNT(r.id)","COUNT(*)");
            case 920 -> "SELECT COUNT(*)"+sql.substring("SELECT COUNT(x.k)".length());
            case 921 -> sql.replace("COUNT(r.id)","COUNT(*) AS 'COUNT(r.id)'");
            default -> throw new AssertionError();
        };
        assertEquals(expected,versions.get(0).asText());
        var result=rows(reader,expected);check(original,result,false);
        assertEquals(switch(line){
            case 918 -> List.of(List.of(3L,2L));
            case 919 -> List.of(List.of(2L));
            case 920 -> List.of(List.of(1L),List.of(0L));
            default -> List.of(List.of(3L));
        },original.data());
        row.put("candidate",expected).put("outcome","SAME_LABELS_TYPES_AND_ROWS").put("verification","REWRITE_METADATA_ONLY");
    }
    // Only the fixture administrator replays exact, predeclared writes. The CLI has SELECT only.
    private static void checkWriteEffects(Connection fixture,ArrayNode evidence,int line,String sql,JsonNode item,boolean hidden)throws Exception{
        assertEquals("REWRITE_METADATA_ONLY",item.at("/verification/reasonCode").asText());
        assertFalse(item.has("measurement"));
        var versions=item.at("/_private/rewriteVersions");
        var result=evidence.addObject().put("line",line).put("rule","insertcolumns").put("verification","REWRITE_METADATA_ONLY");
        if(line>=914){
            result.put("rule","star2columns,insertcolumns").put("original",sql);
            var steps=item.path("rewriteSteps");
            assertEquals(List.of("star2columns","insertcolumns"),steps.findValuesAsText("rule"));
            result.set("steps",steps);
            if(line==916)assertEquals(List.of("RULE_PRECONDITION_NOT_MET","RULE_PRECONDITION_NOT_MET"),steps.findValuesAsText("reasonCode"));
            else{
                assertEquals("/rewriteVersions/0",steps.at("/1/inputSource").asText());
                assertEquals(line==917?"RULE_PRECONDITION_NOT_MET":"CANDIDATE_GENERATED",steps.at("/1/reasonCode").asText());
            }
        }
        if(line==912 || line==916){
            assertTrue(versions.isMissingNode()||versions.isEmpty());
            assertEquals("RULE_PRECONDITION_NOT_MET",item.at("/rewriteSteps/0/reasonCode").asText());
            try(var st=fixture.createStatement()){
                assertEquals(1136,assertThrows(SQLException.class,()->st.executeUpdate(sql)).getErrorCode());
            }
            result.put("outcome","WIDTH_MISMATCH_REFUSED").put("originalErrno",1136);
            return;
        }
        assertEquals("CANDIDATE_GENERATED",item.at("/rewriteSteps/0/reasonCode").asText());
        assertEquals(line==914||line==915?2:1,versions.size());
        String table=line==911?"derived_target":"write_target";
        String columns=line==911?" (`id`, `v`, `d`)":" (`id`, `v`)";
        String candidate=versions.get(versions.size()-1).asText();
        String input=sql;
        if(line>=914){
            String owner=line==917?"`write_source`":"`w`";
            input=sql.replace(line==917?"*":"w.*",owner+".`id`, "+owner+".`v`");
            assertEquals(input,versions.get(0).asText());
            result.put("expanded",input);
        }
        assertEquals(line==917?input:input.replace("INTO "+table,"INTO "+table+columns),candidate);
        String inspect="SELECT id,v"+(line==911?",d":hidden?",hidden":"")+" FROM "+table+" ORDER BY id";
        fixture.setAutoCommit(false);
        Result baseline=rows(fixture,inspect),first=null;
        assertEquals(0,baseline.err());assertEquals(line==911?0:1,baseline.data().size());
        try(var st=fixture.createStatement()){
            for(String q:new LinkedHashSet<>(List.of(sql,input,candidate))){
                try{
                    int affected=st.executeUpdate(q);
                    assertEquals(line==915?1:sql.startsWith("REPLACE")?3:2,affected);
                    Result current=rows(fixture,inspect);
                    assertEquals(0,current.err());assertEquals(line==909?3:2,current.data().size());
                    if(line==911){
                        assertEquals(14,current.data().getFirst().get(2));assertNull(current.data().getLast().get(2));
                    }else{
                        if(line>=913)assertNull(current.data().getLast().get(1));
                        if(hidden)for(var row:current.data())assertEquals(9,row.get(2));
                    }
                    if(first==null)first=current;else check(first,current,true);
                    result.put("affected",affected).put("rows",current.data().size());
                }finally{fixture.rollback();}
                check(baseline,rows(fixture,inspect),true);
            }
        }
        result.put("outcome","SAME_AFFECTED_AND_STORED_ROWS").put("rollbackChecked",true)
              .put("invisibleDefaultChecked",hidden&&line!=911).put("candidate",candidate);
    }
    private static void checkLocalRoute(Connection reader,ArrayNode rows,int line,String rule,String sql,JsonNode item)throws Exception{
        assertEquals("REWRITE_METADATA_ONLY",item.at("/verification/reasonCode").asText());
        assertEquals("CANDIDATE_GENERATED",item.at("/rewriteSteps/0/reasonCode").asText());
        assertEquals(rule,item.at("/rewriteSteps/0/rule").asText());assertFalse(item.has("measurement"));
        var versions=item.at("/_private/rewriteVersions");assertEquals(1,versions.size());
        String candidate=versions.get(0).asText();
        var loc=item.at("/rewriteSteps/0/locations");assertFalse(loc.isEmpty());
        var result=rows.addObject().put("line",line).put("rule",rule).put("verification","REWRITE_METADATA_ONLY");
        var spans=result.putArray("fragments");
        for(var e:loc)spans.add(sql.substring(e.path("start").intValue(),e.path("end").intValue()));
        if(line==907 || line==908){
            assertEquals(sql.replace("INTO nullable_rows","INTO nullable_rows (`id`, `k`)"),candidate);
            result.put("outcome","EXACT_WRITE_PREVIEW_ONLY");return; // Never submit either write.
        }
        assertTrue(candidate.startsWith("SELECT "));assertNotEquals(sql,candidate);
        Result original=rows(reader,sql), rewritten=rows(reader,candidate);
        assertEquals(0,original.err);check(original,rewritten,false);
        assertEquals(line==906?1:2,original.data.size());
        if(line==906)assertEquals(1L,((Number)original.data.getFirst().getFirst()).longValue());
        result.put("outcome","SAME_LABELS_TYPES_AND_ROWS").put("resultRows",original.data.size());
    }
    record Result(int err,List<String> labels,List<Integer> types,List<List<Object>> data){}
    static Result rows(Connection c,String sql)throws Exception{
        try(var st=c.createStatement();var rs=st.executeQuery(sql)){
            var md=rs.getMetaData();var labels=new ArrayList<String>();var types=new ArrayList<Integer>();
            for(int i=1;i<=md.getColumnCount();i++){labels.add(md.getColumnLabel(i));types.add(md.getColumnType(i));}
            var data=new ArrayList<List<Object>>();while(rs.next()){
                var row=new ArrayList<>();for(int i=1;i<=md.getColumnCount();i++)row.add(rs.getObject(i));data.add(row);
            }return new Result(0,labels,types,data);
        }catch(SQLException e){if(e.getErrorCode()==0)throw e;return new Result(e.getErrorCode(),List.of(),List.of(),List.of());}
    }
    static void check(Result a,Result b,boolean ordered){
        assertEquals(0,b.err);assertEquals(a.labels,b.labels);assertEquals(a.types,b.types);
        if(ordered)assertEquals(a.data,b.data);
        else {var counts=new HashMap<List<Object>,Integer>();a.data.forEach(row->counts.merge(row,1,Integer::sum));
            b.data.forEach(row->counts.merge(row,-1,Integer::sum));assertTrue(counts.values().stream().allMatch(n->n==0));}
    }
}
