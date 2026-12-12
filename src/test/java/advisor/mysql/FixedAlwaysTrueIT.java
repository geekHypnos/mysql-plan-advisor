package advisor.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Only the independent test reader executes the unsafe compatibility rendering. */
class FixedAlwaysTrueIT {
    static final Set<Integer> LINES=Set.of(453,457,465,485);
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void preservesDefaultAndReproducesUpstreamDifference(String version)throws Exception{
        String build=WorkloadReleaseIT.jarSha256();
        var json=WorkloadReleaseIT.M;var rows=json.createObjectNode().putArray("classes");
        var cases=new HashMap<String,JsonNode>();
        var source=json.readTree(Path.of("benchmarks/business-sql/parity/fixed-true-controls.json").toFile());
        for(var c:source.path("cases"))if(LINES.contains(c.path("line").asInt())){
            var id=c.path("line").asText();assertNull(cases.put(id,c));
            WorkloadReleaseIT.add(rows,id,"fixture "+id,"1",1,c.path("sql").asText());
        }
        assertEquals(4,cases.size());
        var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","fixed-true",version)),"run-");
        var digest=dir.resolve("digest.json");json.writeValue(digest.toFile(),json.createObjectNode().set("classes",rows));
        var outputs=new HashMap<Boolean,Map<String,String>>();
        for(boolean compat:List.of(false,true)){
            var file=dir.resolve("private-"+compat+".json");
            var command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                "workload","--soar-rewrite","alwaystrue","--format","json","--digest",digest.toString(),"--include-sql","--private-report",file.toString()));
            if(compat)command.addAll(List.of("--accept-soar-semantics","alwaystrue"));
            var proc=new ProcessBuilder(command).redirectOutput(dir.resolve("public-"+compat+".json").toFile()).redirectError(dir.resolve("error-"+compat+".txt").toFile()).start();
            try{assertTrue(proc.waitFor(45,TimeUnit.SECONDS));assertEquals(0,proc.exitValue());}finally{if(proc.isAlive())proc.destroyForcibly();}
            var candidates=new HashMap<String,String>();outputs.put(compat,candidates);
            for(var item:json.readTree(file.toFile()).path("items")){
                String id=item.path("checksum").asText();assertEquals("OFFLINE_MODE",item.at("/verification/reasonCode").asText());
                assertEquals(compat?"SEMANTICS_CHANGE_PREVIEW":"PENDING_VALIDATION",item.at("/candidates/0/kind").asText());
                String candidate=item.at("/_private/candidateSql/0").textValue();assertNotNull(candidate);
                if(compat)assertEquals(cases.get(id).path("candidate").asText(),candidate);
                assertNull(candidates.put(id,candidate));
            }
            assertEquals(cases.keySet(),candidates.keySet());
        }
        var image=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("fixture-local");
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(cmd->cmd.withPlatform("linux/amd64"));
        try(image){
            image.start();
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var st=admin.createStatement()){
                try(var rs=st.executeQuery("SELECT VERSION()")){assertTrue(rs.next());assertEquals(version,rs.getString(1));}
                st.execute("CREATE TABLE tbl(a VARCHAR(12),col INT NULL) ENGINE=InnoDB");
                st.execute("INSERT INTO tbl VALUES('b',1),('other',1),(NULL,1),('b',NULL)");
                st.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");
                st.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
            }
            ObjectNode result=json.createObjectNode().put("mysql",version).put("jarSha256",build).put("commit",source.path("commit").asText());
            var observed=result.putArray("cases");
            try(var check=DriverManager.getConnection(image.getJdbcUrl(),"reader","fixture-pass");var st=check.createStatement()){
                check.setAutoCommit(false);st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
                for(var id:new TreeSet<>(cases.keySet())){
                    var ref=cases.get(id);var line=observed.addObject().put("line",Integer.parseInt(id));
                    for(var pair:List.of(Map.entry("original",ref.path("sql").asText()),Map.entry("fixedCli",ref.path("fixed").asText()),
                            Map.entry("defaultCandidate",outputs.get(false).get(id)),Map.entry("explicitPreview",outputs.get(true).get(id)))){
                        try(var rs=st.executeQuery(pair.getValue())){
                            assertTrue(rs.next());int count=rs.getInt(1);assertFalse(rs.wasNull());assertFalse(rs.next());
                            int want=Set.of("original","defaultCandidate").contains(pair.getKey())?3:id.equals("485")?1:0;
                            assertEquals(want,count,id+" "+pair.getKey());line.put(pair.getKey(),count);
                        }
                    }
                }
                check.rollback();
            }
            assertEquals(build,WorkloadReleaseIT.jarSha256());
            json.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("evidence.json").toFile(),result);
        }
    }
}
