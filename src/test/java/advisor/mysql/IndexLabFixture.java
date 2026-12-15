package advisor.mysql;

import java.nio.file.*;
import java.sql.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.testcontainers.DockerClientFactory;
import static org.junit.jupiter.api.Assertions.*;

record IndexLabFixture(int id,String sql,List<String> tables,SortedMap<String,String> roles,String cells,String seed){
    static String version(String v){
        if(!Set.of("8.0.20","8.0.44","8.4.4").contains(v))throw new IllegalArgumentException();
        return "mysql:"+v;
    }
    static void engine()throws Exception{
        assertTrue(Objects.toString(System.getenv("TESTCONTAINERS_HOST_OVERRIDE"),"").isEmpty());
        assertEquals("true",System.getenv("MYSQL_ADVISOR_IT_TMPFS"));
        var p=new ProcessBuilder("python3","-I","-c","import sys;sys.path.insert(0,'benchmarks/business-sql/auto-optimize');"+
            "from index_lab import verify_engine;print(verify_engine())").start();
        String id=preflight(p,45,TimeUnit.SECONDS);
        var docker=DockerClientFactory.instance();
        assertEquals(java.net.URI.create(System.getenv("DOCKER_HOST")),docker.getTransportConfig().getDockerHost());
        assertTrue(Set.of("localhost","127.0.0.1","::1").contains(docker.dockerHostIpAddress()));
        assertEquals(id,docker.client().infoCmd().exec().getId());
    }
    static String preflight(Process p,long limit,TimeUnit unit)throws Exception{
        try{
            assertTrue(p.waitFor(limit,unit),"engine preflight timeout");
            assertEquals(0,p.exitValue(),"external mysqlqa required");
            String id=new String(p.getInputStream().readAllBytes()).strip();
            assertFalse(id.isBlank());
            return id;
        }finally{p.destroyForcibly();}
    }
    static String install(String key){
        if(key.equals("g_scale.tenant_id"))return "CREATE INDEX idx_tenant_id ON g_scale(tenant_id)";
        if(IndexExperimentIT.cases().values().stream().noneMatch(t->t.indexes().contains(key)))
            throw new IllegalArgumentException();
        return IndexExperimentIT.installSql(key);
    }
    static SortedMap<Integer,IndexLabFixture> cases()throws Exception{
        return parse(Files.readAllLines(Path.of("benchmarks/business-sql/auto-optimize/index-v06.tsv")));
    }
    static SortedMap<Integer,IndexLabFixture> parse(List<String> lines){
        var expected=IndexExperimentIT.cases();
        expected.put(214,new IndexExperimentIT.Trial("SELECT o.tenant_id,o.state,COUNT(*) AS n,SUM(o.amount) AS total "+
            "FROM g_scale o GROUP BY o.tenant_id,o.state HAVING o.tenant_id=99999",null,List.of("g_scale.tenant_id")));
        var all=new TreeMap<Integer,IndexLabFixture>();
        for(String line:lines.subList(1,lines.size())){
            String[] f=line.split("\t");
            assertEquals(9,f.length);
            int id=Integer.parseInt(f[0]);
            var trial=expected.get(id);
            assertNotNull(trial);
            String table=switch(id){case 0->"orders";case 211,213->"covered";case 212->"tickets,peers";case 214->"g_scale";default->"tickets";};
            assertEquals(switch(id){case 0->"rows";case 214->"group2";case 213->"covered";default->"join";},f[1]);
            assertEquals(id==0?"dates-50000":id==214?"skew-100000":"seed-1000",f[3]);
            assertEquals(id==0?"insert,update":id==214?"insert,update,control":"-",f[7]);
            assertEquals(table,f[2]);assertEquals("synthetic",f[8]);
            assertEquals(id==213?"A":id==0||id==214?"ABCD":"AC",f[5]);
            assertEquals(id==213?"EXISTING_PREFIX_COVERS":f[5].equals("AC")?"NO_SAFE_REWRITE":"-",f[6]);
            var roles=new TreeMap<String,String>();
            if(!f[4].equals("-"))for(String pair:f[4].split(" ")){
                var parts=pair.split(":");
                assertEquals(2,parts.length);
                assertNull(roles.put(parts[0],parts[1]));
            }
            assertEquals(trial.indexes(),List.copyOf(roles.keySet()));
            assertNull(all.put(id,new IndexLabFixture(id,trial.sql(),List.of(table.split(",")),roles,f[5],f[3])));
        }
        assertEquals(expected.keySet(),all.keySet());
        return all;
    }
    String reject(List<String> actual){
        if(actual.size()<roles.size())return "MISSING_PROPOSAL";
        if(actual.size()>roles.size())return "UNEXPECTED_PROPOSAL";
        return roles.keySet().equals(new TreeSet<>(actual))?null:"KEY_PART_MISMATCH";
    }
    String selected(String alias,String index){
        // Proposal ownership is narrower than plan usage: both self-join aliases see the same keys.
        String physical=switch(alias){
            case "p"->id==212?"peers":null;
            case "orders"->id==0?"orders":null;
            case "o"->id==214?"g_scale":null;
            case "x","y"->id>=201&&id<=212?tables.getFirst():null;
            default->null;
        };
        if(physical==null||index==null||!index.startsWith("idx_"))return null;
        String key=physical+"."+index.substring(4);
        return roles.containsKey(key)?key:null;
    }
    static void storage(Statement s,ObjectNode side)throws SQLException{
        try{
            var bytes=IndexExperimentIT.allocated(s);
            if(bytes!=null)side.put("secondaryAllocatedBytes",bytes.longValue());
            else side.put("spaceReason","STATISTICS_MISSING");
        }catch(SQLException e){
            if(e.getErrorCode()!=1142&&e.getErrorCode()!=1044&&e.getErrorCode()!=1227)throw e;
            side.put("spaceReason","ACCESS_DENIED");
        }
    }
    static ObjectNode space(ObjectNode a,ObjectNode b){
        var k0=a.path("state").asText().equals("K0")?a:b;
        var k1=k0==a?b:a;
        if(!k0.path("state").asText().equals("K0")||!k1.path("state").asText().equals("K1"))
            throw new IllegalArgumentException("need both states");
        var out=WorkloadReleaseIT.M.createObjectNode();
        var before=k0.path("secondaryAllocatedBytes");
        var after=k1.path("secondaryAllocatedBytes");
        if(!before.isIntegralNumber()||!after.isIntegralNumber())return out.put("status","UNKNOWN");
        return out.put("status","MEASURED").put("deltaBytes",Math.subtractExact(after.longValue(),before.longValue()));
    }
}
