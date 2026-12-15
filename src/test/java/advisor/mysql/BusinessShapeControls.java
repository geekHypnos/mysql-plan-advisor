package advisor.mysql;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import static advisor.mysql.AutoOptimizeIT.*;
import static advisor.mysql.WorkloadReleaseIT.*;
import static org.junit.jupiter.api.Assertions.*;

final class BusinessShapeControls {
    static String sha(byte[] data)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    static List<String> bag(Statement reader,String sql)throws SQLException{
        var rows=new ArrayList<String>();
        try(var rs=reader.executeQuery(sql)){
            while(rs.next()){
                var row=new StringJoiner(",");
                for(int i=1;i<=rs.getMetaData().getColumnCount();i++)row.add(Objects.toString(rs.getString(i),"NULL"));
                rows.add(row.toString());
            }
        }
        return rows.stream().sorted().toList();
    }
    static void check(Statement admin,String version,String fixture)throws Exception{
        var schema=BASE.resolve("business-v04.sql");
        var cases=BASE.resolve("business-v04.tsv");
        String url=fixture.replace("/fixture","/business04");
        var run=Files.createTempDirectory(Files.createDirectories(Path.of("target","business-v04",version)),"run-");
        var meta=M.createObjectNode().put("jar",jarSha256()).put("version",version)
                .put("schema",sha(Files.readAllBytes(schema))).put("cases",sha(Files.readAllBytes(cases)));
        String old=System.getenv("MPA_V03_JAR");
        if(old!=null){
            String baseline=sha(Files.readAllBytes(Path.of(old)));
            assertEquals("6a2f527898559b6c24dc5478637774902dd1db3916bbdaeea5486666cb73e1a3",baseline);
            meta.put("baseline",baseline);
        }
        admin.execute("CREATE DATABASE business04");
        admin.execute("USE business04");
        try{
            for(String sql:Files.readAllLines(schema))admin.execute(sql);
            admin.execute("CREATE USER 'businessreader'@'%' IDENTIFIED BY 'fixture-pass'");
            admin.execute("GRANT SELECT ON business04.* TO 'businessreader'@'%'");
            for(String table:List.of("threads","events_statements_history"))
                admin.execute("GRANT SELECT ON performance_schema."+table+" TO 'businessreader'@'%'");
            var all=Files.readAllLines(cases).stream().skip(1).map(l->l.split("\t")).toList();
            assertEquals(all.size(),all.stream().map(x->x[0]).distinct().count());
            try(var con=DriverManager.getConnection(url,"businessreader","fixture-pass");var reader=con.createStatement()){
                for(String kind:List.of("join3","self","outer","exists")){
                    var group=all.stream().filter(x->kind.equals(x[1])).toList();
                    var input=M.createObjectNode();var rows=input.putArray("classes");
                    var profile=M.createObjectNode().put("url",url).put("user","businessreader").put("sourceSchema","business04");
                    var samples=profile.putObject("samples");
                    for(var test:group){
                        var sql=test[2];var id=Integer.toHexString(160+rows.size()).toUpperCase(Locale.ROOT);
                        add(rows,id,sql.replaceAll("'[^']*'|[0-9]+","?"),""+(100-rows.size()),1,sql);
                        samples.putObject(id).put("schema","business04").put("sha256",sha(sql.getBytes(StandardCharsets.UTF_8)));
                    }
                    var digest=run.resolve(kind+"-digest.json");M.writeValue(digest.toFile(),input);
                    var cfg=run.resolve(kind+"-profile.json");M.writeValue(cfg.toFile(),profile);
                    var priv=run.resolve(kind+"-private.json");
                    var args=new String[]{"workload","--mode","compare","--isolated-readonly","--password-stdin",
                            "--top","100","--target-profile",cfg.toString(),"--digest",digest.toString(),"--auto-shape",kind};
                    var full=new ArrayList<>(List.of(args));
                    full.addAll(List.of("--include-sql","--private-report",priv.toString()));
                    var report=cli(run,kind,0,full.toArray(String[]::new));
                    assertEquals(group.size(),report.path("items").size());
                    assertEquals(group.size(),report.at("/optimizationCoverage/importedTemplates").asInt());
                    long positives=group.stream().filter(v->!v[3].equals("SOURCE_OUTSIDE_COMPARE_SHAPE")).count();
                    assertEquals(positives,report.at("/optimizationCoverage/stages/measured/templates").asInt());
                    assertTrue(report.at("/optimizationCoverage/stages/located/templates").asInt()>=positives);
                    assertFalse(report.toString().contains("_private")||report.toString().contains("2024-02-29"));
                    var details=M.readTree(priv.toFile()).path("items");
                    if(old!=null){
                        args[args.length-1]=group.getFirst()[6];
                        packaged(old,run,kind+"-old",0,args);
                    }
                    for(int i=0;i<group.size();i++){
                        var test=group.get(i);
                        var item=report.path("items").get(i);
                        var opt=item.path("optimization");
                        assertEquals(Integer.toHexString(160+i).toUpperCase(Locale.ROOT),item.path("checksum").asText());
                        if(test[3].equals("SOURCE_OUTSIDE_COMPARE_SHAPE")){
                            assertFalse(opt.has("order"),test[0]);
                            assertEquals(test[3],opt.at("/decision/reasonCode").asText(),()->test[0]+opt);
                            continue;
                        }
                        var expected=Arrays.stream(test[3].split(";")).sorted().toList();
                        assertEquals(expected.size(),opt.path("resultRows").asInt(-1),()->test[0]+opt);
                        assertTrue(opt.at("/candidates/0/equalResults").asBoolean());
                        var candidate=details.get(i).at("/_private/candidateSql/0").asText();
                        var source=run.resolve(test[0]+".sql");Files.writeString(source,test[2]);
                        var saved=run.resolve(test[0]+"-single-private.json");
                        var one=cli(run,test[0]+"-single",0,"compare","--isolated-readonly","--password-stdin","--user","businessreader",
                                "--url",url,"--auto-shape",kind,"--sql-file",source.toString(),"--save-json",saved.toString());
                        assertFalse(one.has("sql") || one.has("_private") || one.toString().contains("2024-02-29"));
                        if(kind.equals("exists")){
                            var hit=one.path("findings").findValues("code");
                            assertTrue(hit.stream().anyMatch(c->c.asText().equals("POSITIVE_EXISTS_SEMIJOIN")));
                        }
                        assertEquals(candidate,M.readTree(saved.toFile()).at("/_private/candidateSql/0").asText());
                        assertEquals(opt.at("/candidates/0/edits"),one.at("/optimization/candidates/0/edits"));
                        assertTrue(one.at("/optimization/candidates/0/equalResults").asBoolean());
                        assertEquals(expected,bag(reader,test[2]));
                        assertEquals(expected,bag(reader,candidate));
                        if(test[0].equals("correlated")){
                            advisor.cli.BusinessMismatch.check(reader,test[2],candidate);
                            var handle=new advisor.core.MysqlAdvisor().prepareAutomatic(test[2],advisor.core.AnalyzeOptions.DEFAULT,
                                    advisor.core.AutomaticShape.Kind.exists);
                            handle.inspectAutomatic(con,false);
                            assertThrows(IllegalArgumentException.class,()->handle.explainGenerated(con,candidate.replace(" GROUP BY b.k","")));
                            handle.inspectAutomatic(con,false); // Failed target validation revokes the previous proof.
                            assertNotNull(handle.explainGenerated(con,candidate));
                        }
                        meta.withObjectProperty("bags").put(test[0],sha(String.join(";",expected).getBytes(StandardCharsets.UTF_8)));
                    }
                }
                var example=M.readTree(run.resolve("exists-private.json").toFile()).at("/items/0/_private");
                admin.execute("DELETE FROM tags");
                for(int i=0;i<2;i++){
                    if(i==1)admin.execute("INSERT INTO tags VALUES(NULL,1),(NULL,2)");
                    assertTrue(bag(reader,example.path("sourceSql").asText()).isEmpty());
                    assertTrue(bag(reader,example.at("/candidateSql/0").asText()).isEmpty());
                }
                meta.put("emptyAndNull",true).put("mismatchRejected",true);
            }
            admin.execute("ALTER TABLE tags ADD created_at DATETIME");
            admin.execute("SET SESSION sql_mode=''");
            admin.execute("INSERT INTO orders VALUES (7,10,'0000-00-00')");
            var right=all.stream().filter(v->v[0].equals("right")).findFirst().orElseThrow();
            var source=run.resolve("invalid.sql");Files.writeString(source,right[2]);
            var rejected=cli(run,"invalid",0,"compare","--isolated-readonly","--password-stdin","--user","businessreader",
                    "--url",url,"--auto-shape","outer","--sql-file",source.toString());
            assertEquals("DATE_INTEGRITY_UNKNOWN",rejected.at("/verification/reasonCode").asText());
            assertFalse(rejected.path("optimization").has("order"));
            meta.put("invalidDateRejected",true);
            admin.execute("ALTER TABLE tags MODIFY k INT UNSIGNED");
            var mismatch=cli(run,"key-domain",1,"compare","--isolated-readonly","--password-stdin","--user","businessreader",
                    "--url",url,"--auto-shape","outer","--sql-file",source.toString());
            assertEquals("KEY_DOMAIN_MISMATCH",mismatch.at("/verification/detailCode").asText());
            assertFalse(mismatch.has("originalPlan"));
            meta.put("keyMismatchRejected",true);
            var self=all.stream().filter(v->v[0].equals("manager")).findFirst().orElseThrow();
            var shape=new advisor.core.MysqlAdvisor().prepareAutomatic(self[2],advisor.core.AnalyzeOptions.DEFAULT,
                    advisor.core.AutomaticShape.Kind.self).extension();
            assertTrue(shape.confirm(admin.getConnection()));
            admin.execute("CREATE TEMPORARY TABLE staff(id INT PRIMARY KEY,manager_id INT,created_at DATETIME(6)) ENGINE=InnoDB");
            try{assertFalse(shape.confirm(admin.getConnection()));}
            finally{admin.execute("DROP TEMPORARY TABLE staff");}
            meta.put("shadowRejected",true);
            M.writeValue(run.resolve("meta.json").toFile(),meta);
        }finally{admin.execute("USE fixture");}
    }
}
