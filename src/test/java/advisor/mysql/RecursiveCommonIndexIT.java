package advisor.mysql;

import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="MPA_SOAR_ORACLE",matches=".+")
class RecursiveCommonIndexIT {
    private final PinnedSoarVirtualOracleIT oracle=new PinnedSoarVirtualOracleIT();
    private final ObjectMapper json=oracle.json;
    static String sha(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void recursiveAdvice(String version)throws Exception{
        var queries=new TreeMap<Integer,String>();
        var corpus=Path.of("benchmarks/business-sql/parity/direct/index-common-cases.jsonl");
        assertEquals("37b958c4f2a5c27dd630e62990030f700d56e0738ac72d35e55110ce0ed9470f",sha(Files.readAllBytes(corpus)));
        for(var line:Files.readAllLines(corpus)){
            var c=json.readTree(line);if("RECURSIVE_ADVISOR_REQUIRES_ENV".equals(c.path("status").asText()))
                assertNull(queries.put(c.required("ordinal").intValue(),c.required("sql").textValue()));
        }
        assertEquals(Set.of(47,48,66,67,69,73),queries.keySet());
        compare(version,"recursive-index",queries);
    }

    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void catalogBoundaries(String version)throws Exception{
        var queries=new TreeMap<Integer,String>();
        int id=100;
        for(String sql:List.of(
                "SELECT id FROM tickets WHERE a=1 AND b=2",
                "SELECT id FROM covered WHERE a=1 AND b=2",
                "SELECT id FROM tickets WHERE a=1 OR b=2",
                "SELECT id FROM tickets WHERE a=1 AND b>2",
                "SELECT id FROM tickets WHERE a=1 AND b>=2",
                "SELECT id FROM tickets WHERE a=1 AND b BETWEEN 2 AND 4",
                "SELECT id FROM tickets WHERE a=1 AND label LIKE '%x'",
                "SELECT id FROM tickets WHERE a=1 AND label LIKE 'x%'",
                "SELECT id FROM tickets WHERE a=1 AND b>2 AND c>3",
                "SELECT t.id FROM tickets t JOIN peers p ON t.a=p.a",
                "SELECT t.id FROM tickets t LEFT JOIN peers p ON t.a=p.a",
                "SELECT t.id FROM tickets t RIGHT JOIN peers p ON t.a=p.a",
                "SELECT t.id FROM tickets t JOIN peers p USING(a)",
                "SELECT x.id FROM tickets x JOIN tickets y ON x.a=y.b WHERE x.c=3",
                "SELECT id FROM tickets WHERE a=1 UNION ALL SELECT id FROM tickets WHERE b=2",
                "SELECT id FROM tickets WHERE EXISTS (SELECT 1 FROM peers WHERE peers.a=tickets.b)",
                "SELECT b,COUNT(*) FROM tickets WHERE a=1 GROUP BY b",
                "SELECT b,COUNT(*) FROM tickets WHERE a>1 GROUP BY b",
                "SELECT a,COUNT(*) FROM tickets WHERE a=1 GROUP BY a",
                "SELECT id FROM tickets WHERE a=1 ORDER BY b",
                "SELECT id FROM tickets ORDER BY b",
                "SELECT id FROM tickets WHERE a=1 ORDER BY b ASC,c DESC",
                "SELECT b,COUNT(*) FROM tickets WHERE a=1 GROUP BY b ORDER BY b",
                "SELECT id FROM covered WHERE a=1",
                "SELECT id FROM covered WHERE b=1",
                "SELECT id FROM tickets WHERE id=1",
                "SELECT id FROM tickets WHERE a=1 AND a=1",
                "SELECT id FROM tickets WHERE a=1 AND b=2 ORDER BY c",
                "SELECT id FROM tickets WHERE a=1 AND b=2 ORDER BY c DESC",
                "SELECT t.id FROM tickets t JOIN peers p ON t.a=p.a WHERE t.b=1 AND p.c=2",
                "UPDATE tickets SET c=7 WHERE a=1",
                "DELETE FROM tickets WHERE b=2",
                "INSERT INTO sink SELECT id FROM tickets WHERE c=3",
                "REPLACE INTO sink SELECT id FROM tickets WHERE c=3",
                "UPDATE tickets t JOIN peers p ON t.a=p.a SET t.c=9 WHERE p.b=1",
                "SELECT t.id FROM tickets t JOIN peers p ON t.a=p.a AND t.b=p.b",
                "SELECT t.id FROM tickets t JOIN peers p ON t.a=p.a WHERE t.a=1",
                "SELECT t.id FROM tickets t JOIN peers p ON t.a=p.a JOIN covered z ON t.c=z.c",
                "SELECT t.id FROM tickets t LEFT JOIN peers p USING(a)",
                "SELECT t.id FROM tickets t RIGHT JOIN peers p USING(a)",
                "SELECT t.id FROM tickets t LEFT JOIN peers p ON t.a=p.a WHERE t.b=1 AND p.c=2",
                "SELECT t.id FROM tickets t LEFT JOIN peers p ON t.a=p.a AND t.b=p.b",
                "SELECT t.id FROM tickets t RIGHT JOIN peers p ON p.a=t.a AND p.b=t.b",
                "SELECT t.id FROM tickets t LEFT JOIN peers p ON t.a=p.a AND p.c=1",
                "SELECT x.id FROM tickets x JOIN tickets y ON x.a=y.b",
                "SELECT x.id FROM tickets x JOIN tickets y ON y.b=x.a",
                "SELECT x.id FROM tickets x JOIN tickets y ON x.a=y.a",
                "SELECT x.id FROM tickets x JOIN tickets y ON x.a=y.b WHERE x.c=1 AND y.a=2",
                "SELECT id FROM tickets WHERE b=1 UNION SELECT id FROM tickets WHERE a=2",
                "SELECT id FROM tickets WHERE a=1 UNION ALL SELECT id FROM tickets WHERE a=2",
                "SELECT id FROM tickets WHERE a=1 UNION ALL SELECT id FROM peers WHERE b=2",
                "SELECT id FROM tickets WHERE a=1 UNION ALL SELECT id FROM tickets WHERE b=2 UNION ALL SELECT id FROM tickets WHERE c=3",
                "SELECT id FROM tickets WHERE a=1 AND b=2 UNION ALL SELECT id FROM tickets WHERE c=3",
                "SELECT id FROM tickets WHERE a=1 UNION ALL SELECT id FROM tickets WHERE b>2",
                "SELECT id FROM peers WHERE b=2 UNION ALL SELECT id FROM tickets WHERE a=1",
                "SELECT id FROM tickets WHERE tickets.a=1 UNION ALL SELECT id FROM peers WHERE peers.b=2",
                "SELECT id FROM tickets t WHERE t.a=1 UNION SELECT id FROM peers p WHERE p.b=2",
                "SELECT id FROM tickets t WHERE a=1 UNION SELECT id FROM peers p WHERE b=2",
                "SELECT id FROM tickets WHERE b=1 UNION SELECT id FROM peers WHERE a=2",
                "SELECT id FROM tickets WHERE a=1 UNION SELECT id FROM peers WHERE a=2",
                "SELECT id FROM tickets WHERE a=1 UNION SELECT id FROM peers WHERE b=2 UNION SELECT id FROM tickets WHERE c=3",
                "SELECT id FROM tickets WHERE a=1 UNION SELECT id FROM covered WHERE b=2",
                "SELECT id FROM tickets WHERE a=1 UNION SELECT id FROM peers WHERE b>2"
        ))queries.put(++id,sql);
        queries.putAll(aliasControls());
        compare(version,"catalog-boundaries",queries);
    }
    static SortedMap<Integer,String> aliasControls(){
        var queries=new TreeMap<Integer,String>();
        int control=200;
        for(String sql:List.of(
                "SELECT x.id FROM tickets x LEFT JOIN tickets y ON x.a=y.b",
                "SELECT x.id FROM tickets x RIGHT JOIN tickets y ON x.a=y.b",
                "SELECT x.id FROM tickets x LEFT JOIN tickets y ON y.b=x.a",
                "SELECT x.id FROM tickets x RIGHT JOIN tickets y ON y.b=x.a",
                "SELECT x.id FROM tickets x LEFT JOIN tickets y ON x.a=y.a",
                "SELECT x.id FROM tickets x LEFT JOIN tickets y USING(a)",
                "SELECT x.id FROM tickets x LEFT JOIN tickets y ON x.a=y.b WHERE x.c=1",
                "SELECT x.id FROM tickets x LEFT JOIN tickets y ON x.a=y.b WHERE x.c=1 AND y.a=2",
                "SELECT x.id FROM tickets x LEFT JOIN tickets y ON x.a=y.b AND x.c=y.a",
                "SELECT x.id FROM tickets x JOIN tickets y ON x.a=y.b AND x.c=y.a",
                "SELECT x.id FROM covered x LEFT JOIN covered y ON x.a=y.b",
                "SELECT x.id FROM tickets x LEFT JOIN tickets y ON x.a=y.b JOIN peers p ON p.c=x.c"
        ))queries.put(++control,sql);
        return queries;
    }

    private void compare(String version,String suite,TreeMap<Integer,String> queries)throws Exception{
        boolean matrix=suite.equals("catalog-boundaries");
        var bin=Path.of(System.getenv("MPA_SOAR_ORACLE")).toRealPath();
        assertEquals(PinnedSoarVirtualOracleIT.SHA,sha(Files.readAllBytes(bin)));
        var jar=Path.of("target/mysql-plan-advisor-0.1-SNAPSHOT.jar").toAbsolutePath();
        var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target",suite,version)),"run-").toAbsolutePath();
        try(var src=oracle.db(version).withDatabaseName("sakila");var tmp=oracle.db(version).withDatabaseName("sakila")){
            src.start();tmp.start();
            for(var db:List.of(src,tmp))try(var c=DriverManager.getConnection(db.getJdbcUrl(),"root",db.getPassword());
                    var s=c.createStatement();var r=s.executeQuery("SELECT VERSION()")){
                assertTrue(r.next());assertEquals(version,r.getString(1));
            }
            try(var c=DriverManager.getConnection(src.getJdbcUrl(),"root",src.getPassword());var s=c.createStatement()){
                for(String def:List.of("address(address varchar(100),postal_code varchar(12),city_id int)",
                        "city(city_id int primary key,city varchar(80),country_id int,last_update datetime)",
                        "country(country_id int primary key)","film(film_id int primary key,language_id int)",
                        "language(language_id int primary key)","actor(first_name varchar(40) primary key,last_name varchar(40),last_update datetime)",
                        "customer_list(ID int,name varchar(80),address varchar(100),SID int,phone varchar(20),city varchar(80))")){
                    s.execute("CREATE TABLE "+def);
                }
                for(String row:List.of("address VALUES ('A','1',1)","city VALUES (1,'C',1,'2006-02-15')",
                        "country VALUES (1)","film VALUES (1,1)","language VALUES (1)","actor VALUES ('A','CHASE','2006-02-15 04:34:33')",
                        "customer_list VALUES (1,'A','A',1,'12','C')"))s.execute("INSERT INTO "+row);
                if(matrix){
                    s.execute("CREATE TABLE tickets(id INT PRIMARY KEY,a INT,b INT,c INT,label VARCHAR(24)) ENGINE=InnoDB");
                    s.execute("CREATE TABLE peers LIKE tickets");
                    s.execute("CREATE TABLE covered LIKE tickets");
                    s.execute("CREATE INDEX idx_ab ON covered(a,b)");
                    s.execute("CREATE TABLE sink(id INT PRIMARY KEY)");
                    for(String t:List.of("tickets","peers","covered"))
                        s.execute("INSERT INTO "+t+" VALUES (1,1,2,3,'xyz'),(2,2,3,4,'ax'),(3,1,4,5,NULL),(4,NULL,3,2,'x')");
                }
                s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");s.execute("GRANT SELECT ON sakila.* TO 'reader'@'%'");
                var cfg=Files.createFile(dir.resolve("oracle.yaml"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                try{
                    Files.writeString(cfg,oracle.dsn("online",src,"reader","fixture-pass")+oracle.dsn("test",tmp,"root",tmp.getPassword())+
                            "allow-online-as-test: false\ndrop-test-temporary: true\nsampling: false\nmin-cardinality: 0\n");
                    var before=snapshot(s,matrix);
                    String sourceHash=sha(json.writeValueAsBytes(before));
                    var profile=json.createObjectNode().put("url","jdbc:mysql://"+src.getHost()+":"+src.getMappedPort(3306)+"/sakila")
                            .put("sourceSchema","sakila").put("user","reader");
                    var samples=profile.putObject("samples");var digest=json.createObjectNode();var classes=digest.putArray("classes");
                    // Known indexed-advice positive: two silent/disabled advisors must not pass.
                    queries.put(0,"SELECT film_id FROM film WHERE language_id=117");
                    // Attests our synthetic replay session only; the historical SQL mode is unknown.
                    String quoteMeaning;
                    try(var reader=DriverManager.getConnection(src.getJdbcUrl(),"reader","fixture-pass");
                        var check=reader.createStatement();var r=check.executeQuery("SELECT @@SESSION.sql_mode")){
                        assertTrue(r.next());String modes=r.getString(1);assertNotNull(modes);
                        quoteMeaning=List.of(modes.split(",")).contains("ANSI_QUOTES")?"IDENTIFIER":"STRING_LITERAL";
                    }
                    for(var e:queries.entrySet()){
                        String id=Integer.toHexString(e.getKey()+1).toUpperCase(Locale.ROOT);
                        WorkloadReleaseIT.add(classes,id,e.getValue(),"1",1,e.getValue());
                        var attested=samples.putObject(id).put("schema","sakila").put("sha256",sha(e.getValue().getBytes(StandardCharsets.UTF_8)));
                        if(e.getKey()==48)attested.put("doubleQuotes",quoteMeaning);
                    }
                    var pf=dir.resolve("profile.json");var in=dir.resolve("digest.json");var out=dir.resolve("workload.json");
                    json.writeValue(pf.toFile(),profile);json.writeValue(in.toFile(),digest);
                    var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar",jar.toString(),
                            "workload","--top","100","--mode","analyze","--soar-rule-policy","--soar-index-advice","--isolated-readonly","--password-stdin",
                            "--target-profile",pf.toString(),"--digest",in.toString(),"--format","json").redirectOutput(out.toFile())
                            .redirectError(dir.resolve("workload-stderr.txt").toFile()).start();
                    try{
                        try(var w=proc.getOutputStream()){w.write("fixture-pass\n".getBytes(StandardCharsets.UTF_8));}
                        assertTrue(proc.waitFor(150,TimeUnit.SECONDS));assertTrue(Set.of(0,1).contains(proc.exitValue()));
                    }finally{if(proc.isAlive())proc.destroyForcibly();}
                    var items=new HashMap<Integer,JsonNode>();
                    for(var item:json.readTree(out.toFile()).required("items"))assertNull(items.put(Integer.parseInt(item.required("checksum").asText(),16)-1,item));
                    assertEquals(queries.keySet(),items.keySet());
                    var report=json.createObjectNode().put("mysql",version).put("jarSha256",sha(Files.readAllBytes(jar))).put("soarSha256",PinnedSoarVirtualOracleIT.SHA);
                    var results=report.putArray("cases");
                    var aliases=matrix?report.putArray("aliasJoins"):null;
                    for(var e:queries.entrySet()){
                        var item=items.get(e.getKey());var stage=item.path("catalogIndexAdvice");
                        var upstream=oracle.report(bin,dir,"-config="+cfg,"-query="+e.getValue());
                        var result=RecursiveIndexComparison.compare(upstream,stage);
                        var row=(matrix && e.getKey()>200?aliases:results).addObject().put("ordinal",e.getKey()).put("control",e.getKey()==0)
                                .put("sqlSha256",sha(e.getValue().getBytes(StandardCharsets.UTF_8)));
                        if(matrix){
                            row.put("sql",e.getValue());
                            row.put("offlineReason",item.at("/indexAdvice/reasonCode").asText());
                            var errors=row.putArray("upstreamErrors");
                            for(var rules:upstream)for(var rule:rules)
                                if(rule.path("Item").asText().startsWith("ERR."))errors.add(rule.get("Item").asText());
                        }
                        if(matrix && (e.getKey()==133 || e.getKey()==134)){
                            // Keep the original failure. Run a separate fixed-oracle control
                            // with only EXPLAIN disabled, on exactly the same fixture.
                            String sql=e.getValue();
                            var isolated=oracle.report(bin,dir,"-config="+cfg,"-explain=false","-query="+sql);
                            var check=row.putObject("indexOnlyControl").put("soarExplain",false);
                            check.set("comparison",json.valueToTree(RecursiveIndexComparison.compare(isolated,stage)));
                            try(var reader=DriverManager.getConnection(src.getJdbcUrl(),"reader","fixture-pass");
                                var read=reader.createStatement()){
                                var error=assertThrows(SQLException.class,()->read.executeQuery("EXPLAIN "+sql));
                                check.put("readerExplainErrno",error.getErrorCode());
                            }
                            try(var plan=s.executeQuery("EXPLAIN "+sql)){check.put("fixtureAdminExplainHasRow",plan.next());}
                        }
                        row.set("comparison",json.valueToTree(result));
                        if(stage.has("additionalFixedReferences")){
                            var extra=stage.required("additionalFixedReferences");
                            assertTrue(extra.required("comparisonOnly").asBoolean());
                            assertEquals("CATALOG_CHECKED",extra.required("reasonCode").asText());
                            var union=stage.deepCopy();
                            var tables=(com.fasterxml.jackson.databind.node.ArrayNode)union.required("tables");
                            for(var t:extra.required("tables")){
                                for(var a:t.required("actions"))assertTrue(a.required("comparisonOnly").asBoolean());
                                tables.add(t);
                            }
                            row.set("additionalFixedReferences",extra);
                            row.set("fixedComparison",json.valueToTree(RecursiveIndexComparison.compare(upstream,union)));
                        }
                        row.put("catalogReason",stage.path("reasonCode").asText());
                        if(e.getKey()==48)row.put("fixtureSourceDoubleQuotes",quoteMeaning);
                        row.put("diagnosisReason",item.at("/diagnosis/reasonCode").asText());
                        row.put("verificationReason",item.at("/verification/reasonCode").asText());
                        if(stage.has("fixedReferenceView")){
                            var view=stage.required("fixedReferenceView");
                            assertTrue(view.required("comparisonOnly").asBoolean());
                            assertFalse(stage.has("additionalFixedReferences"));
                            assertEquals(crossDisplay(e.getKey())?"FIXED_UNQUALIFIED_UNION_DISPLAY":"FIXED_TABLE_GROUPING",view.required("basis").asText());
                            for(var t:view.required("tables"))for(var a:t.required("actions"))
                                assertTrue(a.required("comparisonOnly").asBoolean());
                            row.set("fixedReferenceView",view);
                            row.set("fixedComparison",json.valueToTree(RecursiveIndexComparison.compare(upstream,view)));
                        }
                        row.set("catalogTables",stage.path("tables"));
                        var cases=row.putArray("upstreamIndexCases");
                        if(upstream.size()==1)for(var rule:upstream.elements().next())
                            if(rule.path("Item").asText().startsWith("IDX."))cases.add(rule.path("Case").asText());
                        json.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("comparison.json").toFile(),report);
                    }
                    if(matrix)try(var effects=DriverManager.getConnection(tmp.getJdbcUrl(),"root",tmp.getPassword())){
                        IndexDifferenceEffects.measure(effects,queries,report);
                    }
                    assertEquals(before,snapshot(s,matrix),"source tables changed");
                    report.put("sourceSnapshotSha256",sourceHash).put("sourceUnchanged",true);
                    json.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("comparison.json").toFile(),report);
                    assertEquals("CATALOG_CHECKED",results.get(0).path("catalogReason").asText(),"missing positive control");
                    if(matrix){
                        assertEquals(12,aliases.size());
                        for(var row:aliases)assertEquals("MATCH",row.has("fixedComparison")?
                                row.at("/fixedComparison/status").asText():row.at("/comparison/status").asText(),row::toString);
                    }
                    for(var row:results){
                        if(matrix)checkCatalogBoundary(row);
                        else assertEquals("MATCH",row.at("/comparison/status").asText(),row::toString);
                    }
                }finally{Files.deleteIfExists(cfg);}
            }
        }
    }
    private static boolean crossDisplay(int n){return Set.of(151,155,158,159,160,161,162,163).contains(n);}
    private static void checkCatalogBoundary(JsonNode row){
        int n=row.required("ordinal").asInt();
        var keys=new TreeSet<String>();
        for(var table:row.required("catalogTables"))for(var action:table.required("actions")){
            assertFalse(action.required("executed").asBoolean(true));
            assertEquals("ADD_INDEX",action.required("type").asText());
            assertFalse(action.required("sources").isEmpty());
            for(var source:action.get("sources")){
                keys.add(table.get("table").asText()+":"+source.required("queryBlock").asInt()+":"+
                    source.required("alias").asText()+":"+String.join(",",jsonStrings(action.required("columns"))));
            }
        }
        if(n>=131 && n<=135)assertEquals("METADATA_ONLY",row.required("verificationReason").asText());
        String status=row.at("/comparison/status").asText();
        if(Set.of(114,115,145,146,148,149,152,153,154).contains(n)){
            assertEquals("MATCH",row.at("/fixedComparison/status").asText(),row::toString);
            var sources=new HashSet<String>();
            for(var t:row.required("fixedReferenceView").required("tables")){
                assertEquals("sakila.tickets",t.required("table").asText());
                for(var a:t.required("actions"))for(var ref:a.required("sources"))
                    sources.add(ref.required("queryBlock").asInt()+":"+ref.required("alias").asText());
            }
            assertEquals(switch(n){
                case 114,145,146,148 -> Set.of("0:x","0:y");
                case 152 -> Set.of("0:tickets","1:tickets","2:tickets");
                default -> Set.of("0:tickets","1:tickets");
            },sources);
        }else if(crossDisplay(n)){
            assertEquals("MISMATCH",status);
            assertEquals("MATCH",row.at("/fixedComparison/status").asText(),row::toString);
            var view=row.required("fixedReferenceView");
            assertFalse(view.required("orderGuaranteed").asBoolean(true));
            var bindings=view.required("displayBindings");
            assertEquals(n==161?3:2,bindings.size());
            var expected=new TreeSet<String>();
            for(var b:bindings){
                assertEquals("tickets",b.required("displayTable").asText());
                expected.add("sakila."+b.required("physicalTable").asText()+":"+b.required("queryBlock").asInt()+":"+
                        b.required("alias").asText()+":"+b.required("column").asText());
            }
            assertEquals(expected,keys);
            assertEquals(n==161?3:2,keys.size());
            assertTrue(keys.stream().noneMatch(k->k.contains(",")));
            assertEquals("sakila.tickets",view.at("/tables/0/table").asText());
        }else assertFalse(row.has("fixedReferenceView"));
        switch(n){
            case 116 -> {
                assertEquals("MISMATCH",status);
                assertEquals(Set.of("sakila.peers:1:peers:a"),keys);
                assertTrue(row.required("upstreamIndexCases").isEmpty());
                assertEquals(List.of("`sakila`.`peers` `idx_a` (`a`)"),jsonStrings(row.at("/comparison/extra")));
            }
            case 148 -> {
                assertEquals("MATCH",status);
                assertEquals(Set.of("sakila.tickets:0:x:c,a","sakila.tickets:0:y:a,b"),keys);
            }
            case 145,146,149,152,153,154 -> {
                assertEquals("MISMATCH",status);
                assertTrue(keys.size()>=2);
                if(n!=153)assertTrue(keys.stream().noneMatch(k->k.contains(",")));
            }
            case 155,158,159,160,161,162,163 -> assertTrue(crossDisplay(n));
            case 151 -> {
                assertEquals("MISMATCH",status);
                assertEquals(Set.of("sakila.tickets:0:tickets:a","sakila.peers:1:peers:b"),keys);
                assertEquals(List.of("`sakila`.`tickets` `idx_a_b` (`a`,`b`)"),jsonStrings(row.at("/comparison/missing")));
                assertTrue(row.has("fixedComparison"));
            }
            // The preserved side belongs only to the comparison view.
            case 111,112,139,140,141,142,143,144 -> {
                assertEquals("MISMATCH",status);
                assertEquals("MATCH",row.at("/fixedComparison/status").asText(),row::toString);
                boolean right=n==112 || n==140 || n==143;
                String table=right?"sakila.peers":"sakila.tickets";
                var extra=row.at("/additionalFixedReferences/tables");
                assertEquals(1,extra.size());
                assertEquals(table,extra.at("/0/table").asText());
                assertEquals(1,extra.at("/0/actions").size());
                var action=extra.at("/0/actions/0");
                assertEquals(right?"p":"t",action.at("/sources/0/alias").asText());
                assertEquals(0,action.at("/sources/0/queryBlock").asInt(-1));
                assertEquals(n==142 || n==143?List.of("a","b"):List.of("a"),jsonStrings(action.required("columns")));
                assertFalse(keys.stream().anyMatch(k->k.startsWith(table+":") && k.contains(":a")));
                assertEquals(1,row.at("/comparison/missing").size());
                assertEquals(0,row.at("/comparison/extra").size());
            }
            case 114,115 -> {
                assertEquals("MISMATCH",status,row::toString);
                assertFalse(row.has("additionalFixedReferences"));
                String prefix="`sakila`.`tickets` ";
                assertEquals(List.of(prefix+"`idx_a_b` (`a`,`b`)"),jsonStrings(row.at("/comparison/missing")));
                assertEquals(List.of(prefix+"`idx_a` (`a`)",prefix+"`idx_b` (`b`)"),jsonStrings(row.at("/comparison/extra")));
                assertEquals(n==114?Set.of("sakila.tickets:0:x:a","sakila.tickets:0:y:b","sakila.tickets:0:x:c"):
                        Set.of("sakila.tickets:0:tickets:a","sakila.tickets:1:tickets:b"),keys);
            }
            case 133,134 -> {
                // The read-only oracle also emits an EXPLAIN error. Check its IDX action
                // independently without promoting a partial report to MATCH.
                assertEquals("UNCOMPARABLE",status);
                var control=row.required("indexOnlyControl");
                assertFalse(control.required("soarExplain").asBoolean(true));
                assertEquals("MATCH",control.at("/comparison/status").asText());
                assertEquals(1142,control.required("readerExplainErrno").asInt());
                assertTrue(control.required("fixtureAdminExplainHasRow").asBoolean());
                assertEquals(List.of("ERR.002"),jsonStrings(row.required("upstreamErrors")));
                var ddl=jsonStrings(row.required("upstreamIndexCases"));
                assertEquals(1,ddl.size());
                assertEquals(List.of("`sakila`.`tickets` `idx_c` (`c`)"),RecursiveIndexComparison.keys(ddl.getFirst()));
                assertEquals(Set.of("sakila.tickets:0:tickets:c"),keys);
                assertEquals("CATALOG_CHECKED",row.required("catalogReason").asText());
                assertEquals(ddl.size(),row.required("catalogTables").size());
                assertEquals(RecursiveIndexComparison.keys(ddl.getFirst()),
                        RecursiveIndexComparison.keys(row.at("/catalogTables/0/combinedDdlPreview").asText()));
            }
            default -> assertEquals("MATCH",status,row::toString);
        }
    }
    private static List<String> jsonStrings(JsonNode array){
        assertTrue(array.isArray());
        var values=new ArrayList<String>();
        for(var value:array)values.add(value.textValue());
        return values;
    }
    private static List<String> snapshot(Statement s,boolean matrix)throws SQLException{
        var defs=new ArrayList<String>();
        for(String t:List.of("address","city","country","film","language","actor","customer_list"))
            try(var r=s.executeQuery("SHOW CREATE TABLE "+t)){assertTrue(r.next());defs.add(r.getString(2));}
        if(matrix)for(String t:List.of("tickets","peers","covered","sink")){
            try(var r=s.executeQuery("SHOW CREATE TABLE "+t)){assertTrue(r.next());defs.add(r.getString(2));}
            try(var r=s.executeQuery("SELECT * FROM "+t+" ORDER BY id")){
                while(r.next())for(int i=1;i<=r.getMetaData().getColumnCount();i++)defs.add(r.getString(i));
            }
        }
        return defs;
    }
}
