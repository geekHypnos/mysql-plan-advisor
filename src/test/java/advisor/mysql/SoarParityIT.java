package advisor.mysql;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.concurrent.TimeUnit;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** End-to-end evidence for ordered ALTER and metadata-only write-side index suggestions. */
class SoarParityIT {
    final ObjectMapper mapper=new ObjectMapper();
    String show(Statement s,String table)throws Exception{
        try(var r=s.executeQuery("SHOW CREATE TABLE "+table)){assertTrue(r.next());return r.getString(2);}
    }
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void applyOnlyInDisposableFixture(String version)throws Exception{
        String build=WorkloadReleaseIT.jarSha256();
        var image=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("local-fixture");
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        try(image){
            image.start();
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var s=admin.createStatement()){
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                s.execute("CREATE TABLE tasks(id INT PRIMARY KEY,flag INT,other_id INT,KEY idx_flag(other_id))");
                s.execute("INSERT INTO tasks VALUES (1,314,0),(2,0,1)");
                s.execute("CREATE TABLE baseline LIKE tasks");
                s.execute("CREATE TABLE zz_overlap(a INT,b INT,c INT,KEY idx_a(a),KEY idx_ab(a,b DESC))");
                s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
                s.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
                var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","soar-parity",version)),"run-");
                String sql="DELETE FROM tasks WHERE flag=314";
                var source=mapper.createObjectNode();WorkloadReleaseIT.add(source.putArray("classes"),"AB","delete from tasks where flag=?","1",1,sql);
                String select="SELECT id FROM tasks WHERE other_id=17";
                WorkloadReleaseIT.add(source.withArray("classes"),"AC","select id from tasks where other_id=?","0.5",1,select);
                WorkloadReleaseIT.add(source.withArray("classes"),"AD","skip this fingerprint","0.25",1,"SELECT id FROM tasks");
                String staged="SELECT b FROM zz_overlap WHERE a=2 AND c=3";
                WorkloadReleaseIT.add(source.withArray("classes"),"AE","select b from zz_overlap where a=? and c=?","0.1",1,staged);
                String duplicate="CREATE INDEX IDX_FLAG ON tasks(flag)";
                String newName="ALTER TABLE tasks ADD INDEX idx_other_copy(other_id)";
                WorkloadReleaseIT.add(source.withArray("classes"),"AF","create index idx_flag on tasks(flag)","0.04",1,duplicate);
                WorkloadReleaseIT.add(source.withArray("classes"),"B0","alter table tasks add index idx_other_copy(other_id)","0.03",1,newName);
                String nullSafe="SELECT id FROM tasks WHERE flag <=> 314";
                WorkloadReleaseIT.add(source.withArray("classes"),"B1","select id from tasks where flag <=> ?","0.01",1,nullSafe);
                var config=mapper.createObjectNode().put("show-warnings",true).put("show-last-query-cost",true);
                config.putArray("explain-warn-select-type").add("SIMPLE");config.putArray("blacklist").add("^skip this");
                var profile=mapper.createObjectNode().put("url","jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture")
                        .put("user","reader").put("sourceSchema","source");
                profile.putObject("samples").putObject("AB").put("schema","source")
                    .put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))));
                profile.withObjectProperty("samples").putObject("AC").put("schema","source")
                    .put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(select.getBytes(StandardCharsets.UTF_8))));
                profile.withObjectProperty("samples").putObject("AE").put("schema","source").put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(staged.getBytes(StandardCharsets.UTF_8))));
                for(var pair:Map.of("AF",duplicate,"B0",newName,"B1",nullSafe).entrySet())
                    profile.withObjectProperty("samples").putObject(pair.getKey()).put("schema","source").put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pair.getValue().getBytes(StandardCharsets.UTF_8))));
                var ddl=List.of("ALTER TABLE tasks ADD b INT DEFAULT 17","ALTER TABLE tasks ADD a INT");
                for(var e:Map.of("input",source,"profile",profile,"ddl",ddl,"config",config).entrySet())mapper.writeValue(dir.resolve(e.getKey()+".json").toFile(),e.getValue());
                var path=dir.resolve("private.json");
                var run=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                    "workload","--digest",dir.resolve("input.json").toString(),"--target-profile",dir.resolve("profile.json").toString(),"--mode","analyze",
                    "--isolated-readonly","--password-stdin","--format","json","--soar-index-advice","--soar-index-sample-rows","4","--soar-schema-index-page","1","--soar-schema-index-after","tasks","--reviewed-index-drop","zz_overlap:idx_a:idx_ab","--soar-explain","--soar-trace","--soar-config",dir.resolve("config.json").toString(),"--ordered-ddl",dir.resolve("ddl.json").toString(),
                    "--soar-rewrite","mergealter","--accept-soar-semantics","mergealter","--include-sql","--private-report",path.toString())
                    .redirectOutput(dir.resolve("public.json").toFile()).redirectError(dir.resolve("error.log").toFile()).start();
                try(var in=run.getOutputStream()){in.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
                if(!run.waitFor(90,TimeUnit.SECONDS)){run.destroyForcibly();fail("CLI timeout");}
                assertEquals(0,run.exitValue(),()->dir.toString());
                var report=mapper.readTree(dir.resolve("public.json").toFile());var item=report.at("/items/0");
                var page=report.path("schemaIndexReview");
                assertEquals("PAGE_INSPECTED",page.path("reasonCode").asText(),page::toString);
                assertEquals("D",page.at("/tables/0/overlaps/0/otherParts/1/direction").asText());
                assertEquals("ALTER TABLE `fixture`.`zz_overlap` DROP INDEX `idx_a`",page.at("/dropPreview/ddlPreview").asText());
                assertFalse(page.at("/dropPreview/executed").asBoolean(true));assertTrue(show(s,"zz_overlap").contains("KEY `idx_a`"));
                var stagedPlan=page.at("/proposedReplacements/0");
                assertEquals("idx_a",stagedPlan.path("oldIndex").asText(),page::toString);
                assertEquals("REPLACEMENT_NOT_INSTALLED",stagedPlan.path("reasonCode").asText());
                assertFalse(stagedPlan.has("ddlPreview"));assertFalse(stagedPlan.path("executed").asBoolean(true));
                assertEquals("$.items[3].catalogIndexAdvice.tables[0].actions[0]",stagedPlan.path("addEvidencePath").asText());
                var dupe=java.util.stream.StreamSupport.stream(report.at("/items/4/findings").spliterator(),false).filter(f->"IDX.001".equals(f.path("code").asText())).findFirst().orElseThrow();
                assertEquals("EXISTING_INDEX_NAME",dupe.path("reasonCode").asText());assertEquals(1061,dupe.path("correspondingMysqlErrno").asInt());
                assertFalse(dupe.path("executedDdl").asBoolean(true));
                assertEquals("IDX_FLAG",duplicate.substring(dupe.at("/locations/0/span/start").asInt(),dupe.at("/locations/0/span/end").asInt()));
                assertEquals("METADATA_ONLY",report.at("/items/5/verification/reasonCode").asText());
                assertFalse(report.at("/items/5/findings").toString().contains("IDX.001"));
                var catalogOnly=report.at("/items/6");
                assertEquals("B1",catalogOnly.path("checksum").asText());
                assertEquals("INDEX_METADATA_ONLY",catalogOnly.at("/verification/reasonCode").asText());
                assertTrue(catalogOnly.at("/catalogIndexAdvice/tables/0/combinedDdlPreview").asText().contains("ADD INDEX `idx_flag_2` (`flag`)"));
                assertFalse(catalogOnly.has("measurement"));assertEquals("flag",catalogOnly.at("/indexSample/counts/0/column").asText());
                assertFalse(show(s,"tasks").contains("idx_other_copy"));
                // Independent server oracle: fixture administrator, never the read-only workload connection.
                assertEquals(1061,assertThrows(SQLException.class,()->s.execute(duplicate)).getErrorCode());
                var exp=report.at("/items/1/traditionalPlan");
                var trace=report.at("/items/1/optimizerTrace");assertEquals("CAPTURED",trace.path("reasonCode").textValue(),trace::toString);
                assertTrue(mapper.readTree(mapper.readTree(path.toFile()).at("/items/1/_private/optimizerTrace").textValue()).has("steps"));
                assertEquals("CAPTURED",exp.path("reasonCode").textValue(),report::toString);
                assertEquals(1,exp.path("rowCount").asInt());assertTrue(exp.path("findings").toString().contains("SELECT_TYPE"));
                assertTrue(exp.at("/session/lastQueryCost").isNumber());assertTrue(exp.at("/session/warnings").isArray());
                assertTrue(mapper.readTree(path.toFile()).at("/items/1/_private/traditionalPlan/rows/0").isObject());
                assertEquals("BLACKLISTED_FINGERPRINT",report.at("/items/2/verification/reasonCode").textValue());
                var sample=item.at("/indexSample/counts/0");
                assertEquals("flag",sample.path("column").textValue(),item::toString);assertEquals(2,sample.path("rows").intValue());
                assertEquals(2,sample.path("distinctNonNull").intValue());assertEquals(100.0,sample.path("percent").doubleValue());
                assertEquals("METADATA_ONLY",item.at("/verification/reasonCode").asText());
                assertFalse(report.path("orderedDdl").has("_private"));assertEquals("ALT.002",report.at("/orderedDdl/findings/0/code").asText());
                String index=item.at("/catalogIndexAdvice/tables/0/combinedDdlPreview").asText();assertTrue(index.contains("ADD INDEX `idx_flag_2` (`flag`)"),item::toString);
                // A SELECT-only CLI account could not have deployed either suggestion.
                assertFalse(show(s,"tasks").contains("idx_flag_2"));assertFalse(show(s,"tasks").contains("`b`"));
                String merged=mapper.readTree(path.toFile()).at("/orderedDdl/_private/candidateSql").asText();s.execute(merged);
                for(String q:ddl)s.execute(q.replace("TABLE tasks","TABLE baseline"));
                assertEquals(show(s,"baseline").replace("`baseline`","`tasks`"),show(s,"tasks"));
                var ordered=List.of("CREATE TABLE replay_names (a INT PRIMARY KEY,b INT,KEY idx_b(b))",
                        "CREATE INDEX idx_also_b ON replay_names(b)",
                        "DROP INDEX idx_b ON replay_names","ALTER TABLE replay_names ADD INDEX idx_b(a)",
                        "ALTER TABLE replay_names RENAME INDEX idx_also_b TO idx_new","CREATE INDEX IDX_NEW ON replay_names(a)");
                mapper.writeValue(dir.resolve("name-history.json").toFile(),ordered);
                var historyRun=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                        "workload","--digest",dir.resolve("input.json").toString(),"--ordered-ddl",dir.resolve("name-history.json").toString(),"--format","json")
                        .redirectOutput(dir.resolve("history-report.json").toFile()).redirectError(dir.resolve("history-error.log").toFile()).start();
                if(!historyRun.waitFor(30,TimeUnit.SECONDS)){historyRun.destroyForcibly();fail("history CLI timeout");}
                assertEquals(0,historyRun.exitValue());
                var history=mapper.readTree(dir.resolve("history-report.json").toFile()).at("/orderedDdl/indexNameHistory");
                assertEquals("INDEX_RENAMED",history.at("/steps/4/reasonCode").asText());
                assertEquals(1061,history.at("/steps/5/correspondingMysqlErrno").asInt());
                for(String statement:ordered.subList(0,5))s.execute(statement);
                assertEquals(1061,assertThrows(SQLException.class,()->s.execute(ordered.getLast())).getErrorCode());
                s.execute("CREATE TABLE naming_collision(a_b INT,a INT,b INT,other_id INT,KEY idx_a_b(other_id))");
                var suggestions=List.of(new advisor.core.IndexCandidate("fixture.naming_collision",List.of("a_b"),"",""),
                        new advisor.core.IndexCandidate("fixture.naming_collision",List.of("a","b"),"",""));
                try(var reader=DriverManager.getConnection(image.getJdbcUrl(),"reader","fixture-pass")){
                    var names=new advisor.core.MysqlAdvisor().previewAddIndexNames(reader,suggestions,"idx_");
                    assertEquals(List.of("idx_a_b_2","idx_a_b_3"),names);
                    assertFalse(show(s,"naming_collision").contains("idx_a_b_2"));
                    s.execute(suggestions.getFirst().previewAddIndex(names.getFirst())+", "+suggestions.getLast().previewAddClause(names.getLast()));
                    var installed=show(s,"naming_collision");assertTrue(installed.contains("KEY `idx_a_b_2` (`a_b`)"));
                    assertTrue(installed.contains("KEY `idx_a_b_3` (`a`,`b`)"));
                }
                var merge=mapper.createObjectNode().put("mysql",version).put("jarSha256",build);
                verifyGroupedAndTerminalDdl(dir,s,merge.putArray("stages"));
                verifyProjectedIndexes(dir,s,admin,false);
                verifyProjectedIndexes(dir,s,admin,true);
                s.execute(index);assertTrue(show(s,"tasks").contains("idx_flag_2"));
                try(var r=s.executeQuery("SELECT id,flag,b,a FROM tasks ORDER BY id")){
                    assertTrue(r.next());assertEquals(1,r.getInt(1));assertEquals(314,r.getInt(2));assertEquals(17,r.getInt(3));assertNull(r.getObject(4));
                    assertTrue(r.next());assertEquals(2,r.getInt(1));assertFalse(r.next());
                }
                assertEquals(build,WorkloadReleaseIT.jarSha256());
                mapper.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("merge-evidence.json").toFile(),merge);
                var catalog=mapper.createObjectNode().put("mysql",version).put("jarSha256",build);
                catalog.set("schemaIndexReview",page);
                catalog.set("nameHistory",history);
                catalog.set("nameConflict",dupe);
                catalog.set("installedByFixtureAdmin",item.get("catalogIndexAdvice"));
                catalog.set("trace",trace);
                catalog.set("traditionalPlan",exp);
                for(String type:List.of("int","text")){
                    var steps=catalog.putArray(type+"Checkpoints");
                    for(int at=1;at<=3;at++)steps.add(mapper.readTree(dir.resolve("projected-"+type+"-"+at+".json").toFile()).at("/orderedDdl/indexProbe"));
                }
                mapper.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("catalog-evidence.json").toFile(),catalog);
            }
        }
    }
    /** Never send either DDL stream through the advisor: only the fixture admin applies it. */
    private void verifyGroupedAndTerminalDdl(Path dir,Statement admin,com.fasterxml.jackson.databind.node.ArrayNode stages)throws Exception{
        var grouped=List.of("ALTER TABLE queue_a ADD state INT DEFAULT 12791","ALTER TABLE queue_b ADD flag INT",
                "ALTER TABLE queue_a ADD KEY ix_payload(payload)","ALTER TABLE queue_b ADD extra INT DEFAULT 7");
        var rename=List.of("ALTER TABLE queue_b ADD tail INT DEFAULT 4","ALTER TABLE queue_b RENAME AS queue_done");
        var standalone=List.of("ALTER TABLE queue_done ADD final_flag INT DEFAULT 8","RENAME TABLE queue_done TO queue_archive");
        var expected=List.of(grouped,rename,standalone);
        var candidates=new ArrayList<List<String>>();
        for(int n=0;n<expected.size();n++){
            var input=dir.resolve("group-source-"+n+".json");mapper.writeValue(input.toFile(),expected.get(n));
            var out=dir.resolve("group-public-"+n+".json");var full=dir.resolve("group-private-"+n+".json");
            var cmd=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar",
                    "target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--digest",dir.resolve("input.json").toString(),
                    "--ordered-ddl",input.toString(),"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter",
                    "--format","json","--include-sql","--private-report",full.toString()));
            if(n==0)cmd.add("--independent-ddl-targets");
            var proc=new ProcessBuilder(cmd).redirectOutput(out.toFile()).redirectError(dir.resolve("group-error-"+n+".log").toFile()).start();
            if(!proc.waitFor(30,TimeUnit.SECONDS)){proc.destroyForcibly();fail("group CLI timeout");}
            assertEquals(0,proc.exitValue());var ddl=mapper.readTree(out.toFile()).path("orderedDdl");
            assertFalse(ddl.has("_private"));assertFalse(Files.readString(out).contains("12791"));
            assertEquals("CANDIDATE_GENERATED",ddl.at("/rewrite/reasonCode").asText());
            assertFalse(ddl.at("/rewrite/executableDisplay").asBoolean(true));
            var sql=mapper.readTree(full.toFile()).at("/orderedDdl/_private/candidateSql");
            if(n==0){assertTrue(sql.isArray());assertEquals(2,sql.size());candidates.add(List.of(sql.get(0).textValue(),sql.get(1).textValue()));}
            else{assertTrue(sql.isTextual());candidates.add(List.of(sql.textValue()));}
        }
        // Identical table names under separate schemas allow literal SHOW CREATE comparisons.
        // Check every stage to catch a grouping error that a later rename might hide.
        try{
            for(String db:List.of("original_ddl","candidate_ddl")){
                admin.execute("CREATE DATABASE "+db+" CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
                for(String t:List.of("queue_a","queue_b")){
                    admin.execute("CREATE TABLE "+db+"."+t+"(id INT PRIMARY KEY,payload INT NOT NULL) ENGINE=InnoDB");
                    admin.execute("INSERT INTO "+db+"."+t+" VALUES(1,5),(2,6)");
                }
            }
            for(int stage=0;stage<expected.size();stage++){
                var step=stages.addObject().put("stage",stage);
                step.set("original",mapper.valueToTree(expected.get(stage)));
                step.set("preview",mapper.valueToTree(candidates.get(stage)));
                var tables=step.putArray("tables");
                admin.execute("USE original_ddl");for(String q:expected.get(stage))admin.execute(q);
                admin.execute("USE candidate_ddl");for(String q:candidates.get(stage))admin.execute(q);
                for(String table:List.of("queue_a",List.of("queue_b","queue_done","queue_archive").get(stage))){
                    assertEquals(show(admin,"original_ddl."+table),show(admin,"candidate_ddl."+table));
                    var baseline=fixtureRows(admin,"original_ddl."+table);assertEquals(2,baseline.size());
                    assertEquals(baseline,fixtureRows(admin,"candidate_ddl."+table));
                    tables.addObject().put("name",table).put("equalShowCreate",true)
                            .put("equalRows",true).put("rowCount",baseline.size());
                }
            }
            for(String db:List.of("original_ddl","candidate_ddl"))
                for(String old:List.of("queue_b","queue_done"))
                    assertEquals(1146,assertThrows(SQLException.class,()->show(admin,db+"."+old)).getErrorCode());
        }finally{admin.execute("USE fixture");}
    }
    private List<List<Integer>> fixtureRows(Statement admin,String table)throws SQLException{
        var rows=new ArrayList<List<Integer>>();
        try(var r=admin.executeQuery("SELECT * FROM "+table+" ORDER BY id")){
            int count=r.getMetaData().getColumnCount();
            while(r.next()){
                var row=new ArrayList<Integer>();for(int i=1;i<=count;i++)row.add(r.getObject(i,Integer.class));
                rows.add(row);
            }
        }
        return rows;
    }

    private void verifyProjectedIndexes(Path dir,Statement admin,Connection catalog,boolean textual)throws Exception{
        String table=textual?"ordered_text":"ordered_tasks";String label=textual?"text":"int";
        var ddl=List.of("CREATE TABLE "+table+"(id INT PRIMARY KEY)",
                "ALTER TABLE "+table+" ADD state "+(textual?"VARCHAR(400) CHARACTER SET utf8mb4":"INT")+" NOT NULL",
                "CREATE INDEX ix_state ON "+table+"(state"+(textual?"(191)":"")+")","DROP INDEX ix_state ON "+table);
        String query="SELECT id FROM "+table+" WHERE state="+(textual?"'61703'":"61703");
        mapper.writeValue(dir.resolve("projected-ddl.json").toFile(),ddl);
        var outputs=new ArrayList<com.fasterxml.jackson.databind.JsonNode>();
        // Run all offline probes before the fixture table even exists.
        for(int at=1;at<=3;at++){
            mapper.writeValue(dir.resolve("probe.json").toFile(),Map.of("afterStatement",at,"query",query));
            var out=dir.resolve("projected-"+label+"-"+at+".json");
            var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                    "workload","--digest",dir.resolve("input.json").toString(),"--ordered-ddl",dir.resolve("projected-ddl.json").toString(),
                    "--ordered-index-probe",dir.resolve("probe.json").toString(),"--format","json")
                    .redirectOutput(out.toFile()).redirectError(dir.resolve("probe-error.log").toFile()).start();
            if(!proc.waitFor(30,TimeUnit.SECONDS)){proc.destroyForcibly();fail("probe CLI timeout");}
            assertEquals(0,proc.exitValue());assertFalse(Files.readString(out).contains("61703"));
            outputs.add(mapper.readTree(out.toFile()).at("/orderedDdl/indexProbe"));
        }
        var sdk=new advisor.core.MysqlAdvisor();
        for(int i=0;i<ddl.size();i++){
            admin.execute(ddl.get(i));
            if(i==0)continue;
            var live=sdk.reviewQueryIndexes(catalog,query,advisor.core.AnalyzeOptions.DEFAULT);
            var output=outputs.get(i-1);
            assertTrue(live.warnings().isEmpty(),live.warnings()::toString);
            assertEquals(i!=2, !live.indexCandidates().isEmpty());
            // An offline DDL projection cannot observe the session's InnoDB page size.
            // Keep exact candidate/column/prefix/source comparisons; only this known caveat differs.
            String caveat="行格式或页大小未确认，按保守预算预览，需复核实际引擎限制。";
            var projected=output.required("candidates").deepCopy();
            for(var candidate:projected){
                String message=candidate.required("validation").asText();
                assertTrue(message.contains(caveat));
                ((com.fasterxml.jackson.databind.node.ObjectNode)candidate).put("validation",message.replace(caveat,""));
            }
            assertEquals(mapper.valueToTree(live.indexCandidates()),projected);
            assertEquals(i,output.path("afterStatement").intValue());assertFalse(output.path("executed").asBoolean(true));
        }
    }

}
