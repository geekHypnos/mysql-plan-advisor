package advisor.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static advisor.mysql.MetadataRewriteParityIT.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fixture admin only. Never use generated SQL as input to an admin statement. */
final class OrWriteEffects {
    private static final Path FIXTURE=Path.of("benchmarks/business-sql/acceptance/2026-12-12-or-writes/after.json");
    private static final String SHA="dfa743156056e59eded310b697f96eab514d412167c4e95f768edf42a4ea9540";

    private static final Path JOINS=Path.of("benchmarks/business-sql/acceptance/2026-12-12-or-joins/after.json");
    private static final String JOIN_SHA="1a201cc5b63d9d61c03a1557cdbdd4d0e9e882b7bfe50c142adebab4182f4d07";

    private static JsonNode preview(Path dir,Path fixture,String hash,int count)throws Exception{
        var json=WorkloadReleaseIT.M;
        var bytes=Files.readAllBytes(fixture);
        assertEquals(hash,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        var refs=json.readTree(bytes).path("rows");
        assertEquals(count,refs.size());
        var digest=json.createObjectNode();
        var samples=digest.putArray("classes");
        for(var ref:refs)
            WorkloadReleaseIT.add(samples,ref.path("line").asText(),"synthetic OR "+ref.path("line").asText(),"1",1,ref.path("sql").asText());
        var input=dir.resolve("or-input.json");
        var priv=dir.resolve("or-private.json");
        json.writeValue(input.toFile(),digest);
        var cli=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar","workload","--digest",input.toString(),
                "--top",Integer.toString(count),"--format","json","--soar-rewrite","or2in","--accept-soar-semantics","or2in",
                "--include-sql","--private-report",priv.toString())
                .redirectOutput(dir.resolve("or-public.json").toFile()).redirectError(dir.resolve("or-stderr.txt").toFile()).start();
        try{assertTrue(cli.waitFor(45,TimeUnit.SECONDS));assertEquals(0,cli.exitValue());}
        finally{if(cli.isAlive())cli.destroyForcibly();}
        var items=new HashMap<String,JsonNode>();
        for(var item:json.readTree(priv.toFile()).path("items"))items.put(item.path("checksum").asText(),item);
        assertEquals(refs.size(),items.size());
        for(var ref:refs){
            var item=items.get(ref.path("line").asText());
            assertNotNull(item);
            assertEquals("OFFLINE_MODE",item.at("/verification/reasonCode").asText());
            assertFalse(item.has("measurement"));
            if(ref.path("expectedChange").asBoolean()){
                assertEquals("SEMANTICS_CHANGE_PREVIEW",item.at("/candidates/0/kind").asText());
                assertEquals(ref.path("local"),item.at("/_private/candidateSql"));
            }else{
                assertTrue(item.path("candidates").isEmpty());
                assertEquals("RULE_PRECONDITION_NOT_MET",item.at("/rewriteSteps/0/reasonCode").asText());
            }
        }
        return refs;
    }

    private static void checkJoins(Connection db,Path dir,ObjectNode report)throws Exception{
        var refs=preview(Files.createDirectory(dir.resolve("joins")),JOINS,JOIN_SHA,20);
        var evidence=report.putObject("orJoinEffects").put("fixtureSha256",JOIN_SHA).putArray("cases");
        var json=WorkloadReleaseIT.M;
        for(var ref:refs){
            String original=ref.required("sql").asText();
            var source=rows(db,original);
            assertEquals(0,source.err(),original);
            var fixed=rows(db,ref.required("fixed").asText());
            check(source,fixed,false);
            boolean changed=ref.required("expectedChange").asBoolean();
            // Execute only pinned test texts; preview() checked the actual private
            // output against them. Never turn a runtime candidate into admin SQL.
            if(changed)check(source,rows(db,ref.at("/local/0").asText()),false);
            var row=evidence.addObject().put("line",ref.required("line").asInt())
                    .put("compared",changed?3:2);
            row.set("labels",json.valueToTree(source.labels()));
            row.set("jdbcTypes",json.valueToTree(source.types()));
            row.set("rows",json.valueToTree(source.data()));
        }
    }

    static void compare(Connection admin, Path dir, ObjectNode report)throws Exception{
        var json=WorkloadReleaseIT.M;
        var refs=preview(dir,FIXTURE,SHA,26);
        assertTrue(admin.getAutoCommit());
        try(var s=admin.createStatement()){
            s.execute("CREATE TABLE t(id INT PRIMARY KEY,k INT,active INT) ENGINE=InnoDB");
            s.execute("CREATE TABLE u LIKE t");
            s.execute("CREATE TABLE dest(id INT PRIMARY KEY, UNIQUE KEY slot_id ((id % 100))) ENGINE=InnoDB");
            s.execute("INSERT INTO t VALUES (1,NULL,1),(2,1,0),(3,1,1),(4,4,NULL)");
            s.execute("INSERT INTO u SELECT * FROM t");
            admin.setAutoCommit(false);
            try{
                var initial=state(admin);
                checkJoins(admin,dir,report);
                assertEquals(initial,state(admin));
                var effects=report.putObject("orWriteEffects").put("fixtureSha256",SHA).putArray("cases");
                for(var ref:refs){
                    if(!ref.path("expectedChange").asBoolean())continue;
                    String original=ref.path("sql").asText();
                    var row=effects.addObject().put("line",ref.path("line").asInt());
                    Result read=null;
                    List<Result> written=null;
                    int affected=-1;
                    for(String sql:List.of(original,ref.path("fixed").asText(),ref.path("local").get(0).asText())){
                        try{
                            if(original.startsWith("select")){
                                var result=rows(admin,sql);
                                assertEquals(0,result.err());
                                assertEquals(switch(ref.path("line").asInt()){
                                    case 20,25 -> 4;
                                    case 21 -> 3;
                                    case 22 -> 6;
                                    default -> throw new AssertionError(original);
                                },result.data().size(),sql);
                                if(read==null)read=result;else check(read,result,false);
                                row.put("resultRows",result.data().size());
                            }else{
                                // 101 and 1 share a unique slot, but their stored images differ.
                                // Replacing an identical key-only row need not count as two changes.
                                if(original.startsWith("replace"))s.executeUpdate("INSERT INTO dest VALUES (101)");
                                int count=s.executeUpdate(sql);
                                int expected=switch(ref.path("line").asInt()){
                                    case 4,6,11,13 -> 1;
                                    case 1,2,7,10,16,17 -> 2;
                                    case 3,5,9,12,18,19 -> 3;
                                    case 23 -> 4;
                                    case 24 -> 5;
                                    default -> throw new AssertionError(original);
                                };
                                assertEquals(expected,count,sql);
                                var after=state(admin);
                                if(written==null){affected=count;written=after;}
                                else{assertEquals(affected,count);assertEquals(written,after);}
                                row.put("affected",count);
                                row.set("targetRows",json.valueToTree(after.get(original.startsWith("update") || original.startsWith("delete")?0:2).data()));
                            }
                        }finally{admin.rollback();}
                        assertEquals(initial,state(admin));
                    }
                    row.put("compared",3).put("rollbackChecked",true);
                }
                assertEquals(22,effects.size());
            }finally{admin.rollback();admin.setAutoCommit(true);}
        }
    }
    private static List<Result> state(Connection admin)throws Exception{
        var tables=new ArrayList<Result>();
        for(String name:List.of("t","u","dest")){
            var result=rows(admin,"SELECT * FROM "+name+" ORDER BY id");
            assertEquals(0,result.err());tables.add(result);
        }
        return tables;
    }
}
