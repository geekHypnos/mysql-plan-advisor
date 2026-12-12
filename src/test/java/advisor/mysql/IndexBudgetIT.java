package advisor.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.mysql.WorkloadReleaseIT.*;
import static org.junit.jupiter.api.Assertions.*;

/** Check the packaged sampler and advertised prefix lengths against an actual InnoDB dictionary. */
class IndexBudgetIT {
    private static final Map<String,String> SQL=Map.of(
        "A1","SELECT id FROM ranked WHERE a=1 AND b=2",
        "A2","SELECT id FROM empty_t WHERE a=1",
        "A3","SELECT id FROM over_budget WHERE a=1",
        "A4","SELECT id FROM wide_t WHERE label='ab'",
        "A5","SELECT id FROM wide_t WHERE short_label='ab'",
        "A6","SELECT id FROM wide_t WHERE memo='ab'",
        "A7","SELECT id FROM wide_t WHERE payload='ab'",
        "A8","SELECT id FROM ranked WHERE a=1 AND a=1",
        "A9","SELECT id FROM ranked WHERE id=1");

    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void catalogAndSample(String version)throws Exception{
        var build=jarSha256();
        var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","index-budget",version)),"run-");
        var output=M.createObjectNode().put("mysql",version).put("jarSha256",build);
        var image=new PinnedSoarVirtualOracleIT().db(version);
        try(image){
            image.start();
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var s=admin.createStatement()){
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                s.execute("CREATE TABLE ranked(id INT PRIMARY KEY,a INT,b INT) ENGINE=InnoDB");
                s.execute("CREATE TABLE empty_t LIKE ranked");
                s.execute("CREATE TABLE over_budget LIKE ranked");
                s.execute("INSERT INTO ranked VALUES (1,1,1),(2,1,2),(3,2,3),(4,NULL,4)");
                s.execute("INSERT INTO over_budget SELECT * FROM ranked");
                s.execute("INSERT INTO over_budget VALUES(5,3,5)");
                s.execute("CREATE TABLE wide_t(id INT PRIMARY KEY,label VARCHAR(192),short_label VARCHAR(191),memo TEXT,payload BLOB,"+
                    "KEY qa_label(short_label) INVISIBLE,KEY trunc_label(label(6))) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARACTER SET utf8mb4");
                s.execute("INSERT INTO wide_t VALUES(1,'ab','ab','ab','ab')");
                s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
                s.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
                var profile=M.createObjectNode().put("url","jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture")
                    .put("sourceSchema","fixture").put("user","reader");
                var samples=profile.putObject("samples");var digest=M.createObjectNode();var classes=digest.putArray("classes");
                for(var e:new TreeMap<>(SQL).entrySet()){
                    add(classes,e.getKey(),"fixture "+e.getKey(),"1",1,e.getValue());
                    samples.putObject(e.getKey()).put("schema","fixture").put("sha256",
                        RecursiveCommonIndexIT.sha(e.getValue().getBytes(StandardCharsets.UTF_8)));
                }
                M.writeValue(dir.resolve("profile.json").toFile(),profile);
                M.writeValue(dir.resolve("digest.json").toFile(),digest);
                M.writeValue(dir.resolve("options.json").toFile(),M.createObjectNode().put("index-prefix","qa_").put("max-index-bytes-percolumn",767));
                var before=new SoarParityIT().show(s,"wide_t");
                for(int threshold:List.of(49,50,51)){
                    var items=run(dir,threshold,4,false,false);
                    var sample=items.get("A1").required("indexSample");
                    assertEquals(1,sample.required("aggregateRequests").intValue());
                    var counts=new TreeMap<String,Integer>();
                    for(var count:sample.required("counts")){
                        assertEquals(4,count.required("rows").intValue());
                        counts.put(count.required("column").textValue(),count.required("distinctNonNull").intValue());
                    }
                    assertEquals(Map.of("a",2,"b",4),counts);
                    var ranked=sample.at("/rankedAdvice/tables/0/actions/0/columns");
                    assertEquals(M.readTree(threshold>50?"[\"b\"]":"[\"b\",\"a\"]"),ranked);
                    output.withObjectProperty("thresholds").set(""+threshold,sample);
                    for(String key:List.of("A2","A3")){
                        var skipped=items.get(key).required("indexSample");
                        assertEquals("PARTIAL",skipped.required("reasonCode").textValue());
                        assertEquals(1,skipped.required("aggregateRequests").intValue());
                        assertTrue(skipped.required("counts").isEmpty());assertFalse(skipped.required("warnings").isEmpty());
                        output.withObjectProperty("unmeasured").set(key,skipped.required("warnings"));
                    }
                    assertTrue(items.get("A9").at("/catalogIndexAdvice/tables").isEmpty());
                    assertEquals(1,items.get("A8").at("/catalogIndexAdvice/tables/0/actions").size());
                    var candidates=output.withObjectProperty("ddl");
                    for(var e:Map.of("A4","qa_label_2` (`label`(191))","A5","qa_short_label` (`short_label`)",
                            "A6","qa_memo` (`memo`(191))","A7","qa_payload` (`payload`(765))").entrySet()){
                        var action=items.get(e.getKey()).at("/catalogIndexAdvice/tables/0/actions/0");
                        assertEquals("ALTER TABLE `fixture`.`wide_t` ADD INDEX `"+e.getValue(),action.path("ddlPreview").asText(),action::toString);
                        assertFalse(action.required("executed").booleanValue());
                        candidates.set(e.getKey(),action);
                    }
                }
                var guarded=output.putArray("configuredSampling");
                record Policy(int cap,int requested,int minimum,boolean fixed){}
                for(var policy:List.of(new Policy(8,4,49,false),new Policy(4,8,51,false),
                        new Policy(4,8,50,true),new Policy(4,8,51,true),new Policy(5,8,50,true),new Policy(5,8,51,true))){
                    int cap=policy.cap(),threshold=policy.minimum(),effective=Math.min(cap,policy.requested());
                    boolean fixed=policy.fixed(),oversized=effective<5;
                    var options=M.createObjectNode().put("min-cardinality",threshold).put("max-total-rows",cap);
                    M.writeValue(dir.resolve("options.json").toFile(),options);
                    s.execute("SET GLOBAL log_output='TABLE'");s.execute("TRUNCATE TABLE mysql.general_log");
                    s.execute("SET GLOBAL general_log=ON");
                    Map<String,JsonNode> items;
                    try{items=run(dir,threshold,policy.requested(),true,fixed);}finally{s.execute("SET GLOBAL general_log=OFF");}
                    int checked=0,aggregated=0;
                    try(var r=s.executeQuery("SELECT argument FROM mysql.general_log WHERE command_type='Query' AND user_host LIKE 'reader%'")){
                        while(r.next()){
                            String query=r.getString(1);
                            if(!query.contains("`over_budget`") || !query.startsWith("SELECT /*+ MAX_EXECUTION_TIME"))continue;
                            if(query.contains("COUNT(DISTINCT"))aggregated++;
                            else{assertTrue(query.endsWith(" LIMIT "+effective+",1"));checked++;}
                        }
                    }
                    var sample=items.get("A1").required("indexSample");
                    var five=items.get("A3").required("indexSample");
                    assertEquals(1,checked);assertEquals(oversized?0:1,aggregated);
                    assertEquals(checked,five.required("rowGuardRequests").intValue());
                    assertEquals(aggregated,five.required("aggregateRequests").intValue());
                    if(oversized){
                        assertTrue(five.required("counts").isEmpty());assertEquals("PARTIAL",five.required("reasonCode").textValue());
                    }else{
                        assertEquals(5,five.at("/counts/0/rows").intValue());
                        assertEquals(3,five.at("/counts/0/distinctNonNull").intValue());
                        assertEquals(60,five.at("/counts/0/percent").doubleValue());
                    }
                    assertEquals(effective,sample.required("maxRowsPerTable").intValue());
                    assertEquals(1,sample.required("rowGuardRequests").intValue());
                    assertEquals(1,sample.required("aggregateRequests").intValue());
                    assertEquals(threshold,sample.required("minDistinctPercent").doubleValue());
                    assertEquals(output.at("/thresholds/"+threshold+"/counts"),sample.required("counts"));
                    assertEquals(output.at("/thresholds/"+threshold+"/rankedAdvice/tables/0/actions/0/columns"),
                        sample.at("/rankedAdvice/tables/0/actions/0/columns"));
                    var assumptions=five.required("fixedPolicyAssumptions");
                    assertEquals(fixed&&oversized?1:0,assumptions.size());
                    if(fixed&&oversized){
                        assertEquals("SOAR_C12AE96_OVER_MAX_TOTAL_ROWS",assumptions.get(0).required("basis").asText());
                        assertEquals(50,assumptions.get(0).required("rankingPercent").intValue());
                        assertFalse(assumptions.get(0).required("measured").asBoolean(true));
                        assertEquals("a",assumptions.get(0).required("column").asText());
                    }
                    assertEquals(fixed&&oversized&&threshold==51?0:1,five.at("/rankedAdvice/tables").size());
                    assertTrue(sample.required("fixedPolicyAssumptions").isEmpty());
                    var test=guarded.addObject().put("fixedOverBudget",fixed).put("requestedRows",policy.requested()).put("serverFiveRowGuards",checked)
                        .put("serverFiveRowAggregates",aggregated);
                    test.set("config",options);test.set("fourRows",sample);test.set("fiveRows",five);
                }
                assertEquals(before,new SoarParityIT().show(s,"wide_t"));
                // Only the isolated fixture admin runs the exact allowlisted DDL after preview checks.
                for(var action:output.required("ddl"))s.execute(action.required("ddlPreview").textValue());
                var installed=new TreeMap<String,Integer>();
                try(var r=s.executeQuery("SHOW INDEX FROM wide_t")){
                    while(r.next())if(r.getString("Key_name").startsWith("qa_") && "YES".equals(r.getString("Visible")))
                        installed.put(r.getString("Key_name"),r.getInt("Sub_part"));
                }
                assertEquals(Map.of("qa_label_2",191,"qa_short_label",0,"qa_memo",191,"qa_payload",765),installed);
                output.set("installedByFixtureAdmin",M.valueToTree(installed));
            }
        }
        assertEquals(build,jarSha256());
        M.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("evidence.json").toFile(),output);
    }
    private Map<String,JsonNode> run(Path dir,int threshold,int requested,boolean configured,boolean fixed)throws Exception{
        var file=Files.createTempFile(dir,configured?"configured-":"public-",".json");
        var args=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
            "workload","--mode","analyze","--soar-index-advice","--soar-rule-policy","--soar-config",dir.resolve("options.json").toString(),
            "--soar-index-sample-rows",Integer.toString(requested),"--isolated-readonly","--password-stdin",
            "--target-profile",dir.resolve("profile.json").toString(),"--digest",dir.resolve("digest.json").toString(),"--format","json"));
        if(!configured)args.addAll(List.of("--soar-index-min-percent",""+threshold));
        else if(fixed)args.add("--soar-index-fixed-over-budget");
        var proc=new ProcessBuilder(args).redirectOutput(file.toFile()).redirectError(dir.resolve("stderr.txt").toFile()).start();
        try{
            try(var w=proc.getOutputStream()){w.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
            assertTrue(proc.waitFor(90,TimeUnit.SECONDS));assertEquals(0,proc.exitValue());
        }finally{if(proc.isAlive())proc.destroyForcibly();}
        var items=new HashMap<String,JsonNode>();
        for(var item:M.readTree(file.toFile()).required("items"))assertNull(items.put(item.get("checksum").asText(),item));
        assertEquals(SQL.keySet(),items.keySet());
        return items;
    }
}
