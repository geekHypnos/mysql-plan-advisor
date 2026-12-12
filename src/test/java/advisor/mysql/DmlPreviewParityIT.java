package advisor.mysql;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
class DmlPreviewParityIT {
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44"})
    void readPreviewIsNotAffectedRows(String version)throws Exception{
        String build=WorkloadReleaseIT.jarSha256();
        var json=WorkloadReleaseIT.M;var refs=json.readTree(Path.of("src/test/resources/fixtures/soar-dml-preview-7.json").toFile());
        var dir=Files.createTempDirectory(Files.createDirectories(Path.of("target","preview-dml",version)),"run-");
        var input=json.createObjectNode();var classes=input.putArray("classes");
        for(var r:refs)WorkloadReleaseIT.add(classes,r.path("line").asText(),"public fixture "+r.path("line").asText(),"1",1,r.path("sql").asText());
        var digest=dir.resolve("input.json");json.writeValue(digest.toFile(),input);
        var priv=dir.resolve("private.json");var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-jar","target/mysql-plan-advisor-0.1-SNAPSHOT.jar",
                "workload","--digest",digest.toString(),"--format","json","--soar-rewrite","dml2select","--include-sql","--private-report",priv.toString())
                .redirectOutput(dir.resolve("public.json").toFile()).redirectError(dir.resolve("stderr.txt").toFile()).start();
        try{assertTrue(proc.waitFor(45,TimeUnit.SECONDS));assertEquals(0,proc.exitValue());}finally{if(proc.isAlive())proc.destroyForcibly();}
        var items=new HashMap<String,JsonNode>();for(var it:json.readTree(priv.toFile()).path("items"))items.put(it.path("checksum").asText(),it);
        var out=json.createObjectNode().put("mysql",version).put("jarSha256",build);var observed=out.putArray("cases");
        var image=MysqlTestFixture.container("mysql:"+version).withDatabaseName("fixture").withPassword("fixture-local");
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(cmd->cmd.withPlatform("linux/amd64"));
        try(image){image.start();
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var s=admin.createStatement()){
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                OrWriteEffects.compare(admin,dir,out);
                s.execute("CREATE TABLE city(city_id INT AUTO_INCREMENT PRIMARY KEY,country_id INT,city VARCHAR(40),last_update DATETIME) ENGINE=InnoDB");
                s.execute("CREATE TABLE country(country_id INT PRIMARY KEY,country VARCHAR(40)) ENGINE=InnoDB");
                s.execute("CREATE TABLE address(address_id INT PRIMARY KEY,city_id INT) ENGINE=InnoDB");
                s.execute("INSERT INTO city VALUES(1,10,'one',NULL),(10,10,'ten',NULL),(20,20,'twenty',NULL),(30,NULL,'orphan',NULL)");
                s.execute("INSERT INTO country VALUES (10,'x'),(20,'y')");s.execute("INSERT INTO address VALUES(101,10),(102,10)");
                s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'fixture-pass'");s.execute("GRANT SELECT ON fixture.* TO 'reader'@'%'");
                var expected=Map.of(537,List.of(1,2),543,List.of(3,5),546,List.of(3,5),552,List.of(1,2),555,List.of(2,2),573,List.of(1,1),576,List.of(1,1));
                try(var reader=DriverManager.getConnection(image.getJdbcUrl(),"reader","fixture-pass");var st=reader.createStatement()){
                    reader.setAutoCommit(false);st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
                    var tables=List.of("city","country","address");var baseline=tables.stream().map(t->{
                        try{return MetadataRewriteParityIT.rows(reader,"SELECT * FROM "+t);}catch(Exception e){throw new RuntimeException(e);}
                    }).toList();
                    admin.setAutoCommit(false);
                    for(var ref:refs){
                        int n=ref.path("line").asInt();var it=items.get(""+n);assertNotNull(it);
                        assertEquals("OFFLINE_MODE",it.at("/verification/reasonCode").asText());
                        assertEquals("ACCESS_PREVIEW_ONLY",it.at("/candidates/0/kind").asText());
                        String candidate=it.at("/_private/candidateSql/0").asText();
                        var fixed=MetadataRewriteParityIT.rows(reader,ref.path("fixed").asText());
                        assertEquals(0,fixed.err());MetadataRewriteParityIT.check(fixed,MetadataRewriteParityIT.rows(reader,candidate),false);
                        assertEquals(expected.get(n).get(0),fixed.data().size());
                        int affected;try{affected=s.executeUpdate(ref.path("sql").asText());}finally{admin.rollback();}
                        assertEquals(expected.get(n).get(1),affected);
                        for(int j=0;j<tables.size();j++)MetadataRewriteParityIT.check(baseline.get(j),MetadataRewriteParityIT.rows(admin,"SELECT * FROM "+tables.get(j)),false);
                        var row=observed.addObject().put("line",n).put("candidate",candidate).put("equalReadProjection",true)
                                .put("previewRows",fixed.data().size()).put("fixtureAffectedRows",affected).put("fixtureDataRestored",true);
                        row.set("columnLabels",json.valueToTree(fixed.labels()));row.set("jdbcTypes",json.valueToTree(fixed.types()));
                    }
                    reader.rollback();
                }
            }
        }
        assertEquals(7,observed.size());assertEquals(build,WorkloadReleaseIT.jarSha256());
        json.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("evidence.json").toFile(),out);
    }
}
