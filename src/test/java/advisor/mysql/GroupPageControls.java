package advisor.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static advisor.mysql.BusinessShapeControls.sha;
import static advisor.mysql.AutoOptimizeIT.*;
import static advisor.mysql.WorkloadReleaseIT.*;
import static org.junit.jupiter.api.Assertions.*;

/** Packaged commands only. Fixture loader is separate from the measured read-only identity. */
final class GroupPageControls {
    private static final String OLD="375d20f87da51321386e8025955750949607034885fa69f759c5777167782190";
    private static final Path CASES=BASE.resolve("group-page-v05.tsv"),SCHEMA=BASE.resolve("group-page-v05.sql");
    private final Map<String,String> results=new TreeMap<>();
    private final Path run;
    private final String url;
    private final String old=System.getenv("MPA_V04_JAR");
    private final List<String[]> cases;
    GroupPageControls(String version,String fixture)throws Exception{
        run=Files.createTempDirectory(Files.createDirectories(Path.of("target","group-page-v05",version)),"run-");
        url=fixture.replace("/fixture","/lab05");
        cases=Files.readAllLines(CASES).stream().skip(1).map(s->s.split("\t",-1)).toList();
        assertEquals(cases.size(),cases.stream().map(v->v[0]).distinct().count());
    }
    static void check(Statement admin,String version,String fixture)throws Exception{
        new GroupPageControls(version,fixture).check(admin,version);
    }
    private void check(Statement admin,String version)throws Exception{
        var meta=M.createObjectNode().put("version",version).put("jar",jarSha256())
                .put("schema",sha(Files.readAllBytes(SCHEMA))).put("cases",sha(Files.readAllBytes(CASES)));
        if(old!=null){
            assertEquals(OLD,sha(Files.readAllBytes(Path.of(old))));
            meta.put("baseline",OLD);
        }
        admin.execute("CREATE DATABASE lab05");
        admin.execute("USE lab05");
        try{
            for(String sql:Files.readAllLines(SCHEMA))admin.execute(sql);
            admin.execute("CREATE USER 'labreader'@'%' IDENTIFIED BY 'fixture-pass'");
            admin.execute("GRANT SELECT ON lab05.* TO 'labreader'@'%'");
            for(String user:List.of("nocounters","denied")){
                admin.execute("CREATE USER '"+user+"'@'%' IDENTIFIED BY 'fixture-pass'");
                admin.execute("GRANT SELECT ON lab05."+(user.equals("denied")?"digits":"*")+" TO '"+user+"'@'%'");
            }
            for(String table:List.of("threads","events_statements_history"))
                admin.execute("GRANT SELECT ON performance_schema."+table+" TO 'labreader'@'%'");
            try(var c=DriverManager.getConnection(url,"labreader","fixture-pass");var reader=c.createStatement()){
                for(String kind:List.of("group2","page2"))matrix(kind,reader);
            }
            for(String[] test:List.of(cases.getFirst(),cases.stream().filter(c->c[0].equals("offset1000")).findFirst().orElseThrow())){
                var shape=advisor.core.AutomaticShape.Kind.valueOf(test[1]);
                var prep=new advisor.core.MysqlAdvisor().prepareAutomatic(test[2],advisor.core.AnalyzeOptions.DEFAULT,shape);
                String name=shape.name().equals("group2")?"g_orders":"p_orders";
                admin.execute("CREATE TEMPORARY TABLE "+name+" LIKE "+(name.equals("g_orders")?"g_scale":"p_scale"));
                assertFalse(prep.extension().confirm(admin.getConnection()));
                admin.execute("DROP TEMPORARY TABLE "+name);
            }
            meta.put("shadowRejected",true);
            meta.set("results",M.valueToTree(results));
            M.writeValue(run.resolve("meta.json").toFile(),meta);
        }finally{admin.execute("USE fixture");}
    }
    static List<String> rows(Statement s,String sql,boolean ordered)throws Exception{
        if(!ordered)return BusinessShapeControls.bag(s,sql);
        var out=new ArrayList<String>();
        try(var rs=s.executeQuery(sql)){
            while(rs.next())out.add(rs.getString(1)+","+rs.getString(2));
        }
        return out;
    }
    private static String hash(String text)throws Exception{return sha(text.getBytes(StandardCharsets.UTF_8));}
    private void matrix(String kind,Statement reader)throws Exception{
        boolean page=kind.equals("page2");
        var group=cases.stream().filter(c->c[1].equals(kind)).toList();
        var input=M.createObjectNode();var classes=input.putArray("classes");
        var profile=M.createObjectNode().put("url",url).put("user","labreader").put("sourceSchema","lab05");
        var proofs=profile.putObject("samples");
        for(var test:group){
            var id=String.format("%02X",160+classes.size());
            add(classes,id,test[2].replaceAll("[0-9]+","?"),""+(100-classes.size()),1,test[2]);
            proofs.putObject(id).put("schema","lab05").put("sha256",hash(test[2]));
        }
        var cfg=run.resolve(kind+"-profile.json");var digest=run.resolve(kind+"-digest.json");
        M.writeValue(cfg.toFile(),profile);M.writeValue(digest.toFile(),input);
        var args=new ArrayList<>(List.of("workload","--mode","compare","--isolated-readonly","--password-stdin",
                "--top","100","--target-profile",cfg.toString(),"--digest",digest.toString(),"--auto-shape",kind));
        if(old!=null){
            var legacy=new ArrayList<>(args);legacy.set(legacy.size()-1,group.getFirst()[5]);
            packaged(old,run,kind+"-old",0,legacy.toArray(String[]::new));
        }
        var priv=run.resolve(kind+"-private.json");
        var full=new ArrayList<>(args);full.addAll(List.of("--include-sql","--private-report",priv.toString()));
        var report=cli(run,kind,0,full.toArray(String[]::new));
        assertEquals(group.size(),report.path("items").size());
        var details=M.readTree(priv.toFile()).path("items");
        for(int i=0;i<group.size();i++){
            var test=group.get(i);
            var item=report.path("items").get(i);
            assertEquals(String.format("%02X",160+i),item.path("checksum").asText());
            var opt=item.path("optimization");
            if(!test[4].equals("MEASURED")){
                assertTrue(item.toString().contains(test[4]),()->test[0]+item.path("verification"));
                assertFalse(opt.has("order"));continue;
            }
            assertTrue(opt.at("/candidates/0/equalResults").asBoolean(),()->test[0]+opt);
            assertEquals(8,opt.at("/candidates/0/rounds").size());
            var expected=test[3].isEmpty()?List.<String>of():Arrays.asList(test[3].split(";"));
            if(!page && !expected.isEmpty())Collections.sort(expected);
            assertEquals(expected.size(),opt.path("resultRows").asInt(-1));
            var candidate=details.get(i).at("/_private/candidateSql/0").asText();
            assertFalse(candidate.isBlank());
            assertEquals(expected,rows(reader,test[2],page),test[0]);
            assertEquals(expected,rows(reader,candidate,page),test[0]);
            results.put(test[0],hash(String.join(";",expected)));
            if(i==0){
                String broken=page?candidate.replace("mpa_row.id DESC","mpa_row.id ASC"):
                        candidate.replace("SUM(o.amount)","COUNT(o.amount)");
                advisor.cli.BusinessMismatch.check(reader,test[2],candidate,broken,page);
            }
            var file=run.resolve(test[0]+".sql");Files.writeString(file,test[2]);
            var saved=run.resolve(test[0]+"-private.json");
            var single=cli(run,test[0],0,"compare","--isolated-readonly","--password-stdin","--user","labreader",
                    "--url",url,"--auto-shape",kind,"--sql-file",file.toString(),"--save-json",saved.toString());
            assertFalse(single.has("sql")||single.has("_private"));
            assertEquals(candidate,M.readTree(saved.toFile()).at("/_private/candidateSql/0").asText());
            assertEquals(opt.at("/candidates/0/edits"),single.at("/optimization/candidates/0/edits"));
            assertTrue(single.at("/optimization/candidates/0/equalResults").asBoolean());
        }
        var second=group.stream().filter(v->v[0].equals(page?"offset1020":"selective")).findFirst().orElseThrow()[2];
        if(!page)second=group.getFirst()[2].replace("=7","=8");
        if(old!=null){
            var legacy=new ArrayList<>(args);legacy.set(legacy.size()-1,group.getFirst()[5]);
            var secondDigest=run.resolve(kind+"-second.json");
            var secondInput=M.createObjectNode();
            add(secondInput.putArray("classes"),"A0",second.replaceAll("[0-9]+","?"),"1",1,second);
            var next=profile.deepCopy();
            next.withObjectProperty("samples").withObjectProperty("A0").put("sha256",hash(second));
            M.writeValue(cfg.toFile(),next);M.writeValue(secondDigest.toFile(),secondInput);
            legacy.set(legacy.indexOf(digest.toString()),secondDigest.toString());
            packaged(old,run,kind+"-second-old",0,legacy.toArray(String[]::new));
        }
        proofs.withObjectProperty("A0").put("secondSha256",hash(second));
        M.writeValue(cfg.toFile(),profile);
        var replay=M.createObjectNode().put("version",1);
        replay.putObject("templates").putObject("A0").put("sql",second);
        var rf=run.resolve(kind+"-samples.json");M.writeValue(rf.toFile(),replay);
        args.set(args.indexOf("100"),"1");
        args.addAll(List.of("--replay-file",rf.toString(),"--include-sql","--private-report",run.resolve(kind+"-replay-private.json").toString()));
        var result=cli(run,kind+"-replay",0,args.toArray(String[]::new));
        assertEquals(36,result.at("/replayBudget/businessExecutions").asInt(-1),()->result.at("/items/0/replay/status").asText());
        args.subList(args.indexOf("--include-sql"),args.size()).clear();
        for(String user:List.of("nocounters","denied")){
            profile.put("user",user);M.writeValue(cfg.toFile(),profile);
            var bad=cli(run,kind+"-"+user,0,args.toArray(String[]::new));
            assertEquals("INCONCLUSIVE",bad.at("/items/0/replay/status").asText());
            assertEquals(user.equals("denied")?0:36,bad.at("/replayBudget/businessExecutions").asInt(-1));
            assertEquals(0,bad.at("/replayBudget/completedSamples").asInt(-1));
        }
        profile.put("user","labreader");M.writeValue(cfg.toFile(),profile);
    }
}
