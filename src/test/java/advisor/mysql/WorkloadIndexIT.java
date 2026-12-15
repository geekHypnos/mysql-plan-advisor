package advisor.mysql;

import advisor.cli.IndexAdmission;
import advisor.core.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.io.*;
import java.security.*;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static advisor.mysql.WorkloadReleaseIT.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkloadIndexIT {
    @ParameterizedTest @ValueSource(strings={"8.0.20","8.0.44","8.4.4"})
    void matrix(String version)throws Exception{
        IndexLabFixture.engine();
        var image=MysqlTestFixture.container(IndexLabFixture.version(version)).withDatabaseName("fixture")
            .withPassword("local-fixture").withImagePullPolicy(img->false);
        if(version.endsWith(".20"))image.withCreateContainerCmdModifier(c->c.withPlatform("linux/amd64"));
        try(image){
            image.start();
            String url="jdbc:mysql://"+image.getHost()+":"+image.getMappedPort(3306)+"/fixture";
            try(var admin=DriverManager.getConnection(image.getJdbcUrl(),"root",image.getPassword());var s=admin.createStatement()){
                s.setQueryTimeout(60);
                try(var r=s.executeQuery("SELECT VERSION()")){assertTrue(r.next());assertEquals(version,r.getString(1));}
                IndexExperimentIT.seed(s);
                s.execute("CREATE TABLE skew(id INT PRIMARY KEY,tenant_id INT,state INT,active INT,amount INT) ENGINE=InnoDB");
                s.execute("INSERT INTO skew SELECT n+1,IF(n<90000,1,n),n%10,1,n%100 FROM "+
                    "(SELECT a.id-1+1000*(b.id-1) n FROM seed a JOIN seed b ON b.id<=100) AS nums");
                var groups=new LinkedHashMap<List<String>,List<IndexLabFixture>>();
                for(var f:IndexLabFixture.cases().values())groups.computeIfAbsent(List.copyOf(f.roles().keySet()),k->new ArrayList<>()).add(f);
                assertEquals(2,groups.get(List.of("tickets.b")).size());
                for(var group:groups.values())experiment(s,url,group);
            }
        }
    }
    static String cloneData(Statement s,List<String> tables)throws Exception{
        var sha=MessageDigest.getInstance("SHA-256");
        try(var out=new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),sha))){
            for(String table:tables){
                String seed=switch(table){case "orders"->"dates";case "g_scale"->"skew";default->"seed";};
                s.execute("CREATE TABLE "+table+" LIKE "+seed);
                s.execute("INSERT INTO "+table+" SELECT * FROM "+seed+(table.equals("peers")?" WHERE id<=100":""));
                if(table.equals("covered"))s.execute("CREATE INDEX idx_ab ON covered(a,b)");
                try(var r=s.executeQuery("SHOW CREATE TABLE "+table)){assertTrue(r.next());out.writeUTF(r.getString(2));}
                try(var r=s.executeQuery("SELECT * FROM "+table+" ORDER BY id")){
                    var md=r.getMetaData();
                    int cols=md.getColumnCount(),count=0;
                    out.writeInt(cols);
                    for(int i=1;i<=cols;i++)out.writeUTF(md.getColumnTypeName(i));
                    while(r.next()){
                        count++;
                        for(int i=1;i<=cols;i++){
                            byte[] bytes=r.getBytes(i);
                            out.writeInt(bytes==null?-1:bytes.length);
                            if(bytes!=null)out.write(bytes);
                        }
                    }
                    out.writeInt(count);
                    assertEquals(switch(table){case "orders"->50000;case "peers"->100;case "g_scale"->100000;default->1000;},count);
                }
            }
        }
        return HexFormat.of().formatHex(sha.digest());
    }
    static void verify(Connection reader,IndexLabFixture f,OptimizationCandidates.Choice choice)throws Exception{
        var keys=IndexAdmission.proposals(reader,f.id(),choice==null?f.sql():choice.sql());
        var actual=new ArrayList<String>();
        for(var k:keys){
            assertTrue(k.prefixLengths().isEmpty());
            String key=k.table()+"."+String.join("_",k.columns());
            actual.add(key);
        }
        assertNull(f.reject(actual),"case "+f.id()+" "+keys);
        for(int i=0;i<keys.size();i++){
            String key=actual.get(i);
            var cols=key.split("[.]")[1];
            assertEquals(key.equals("orders.created_at")||key.equals("g_scale.tenant_id")?List.of(cols):List.of(cols.split("_")),keys.get(i).columns());
            assertEquals(List.of(new IndexCandidate.Source(0,f.roles().get(key))),keys.get(i).sources(),"case "+f.id());
        }
    }
    static void experiment(Statement s,String url,List<IndexLabFixture> group)throws Exception{
        var first=group.getFirst();
        var keys=List.copyOf(first.roles().keySet());
        var frozen=new HashMap<Integer,OptimizationCandidates.Choice>();
        String digest=null;
        for(boolean installed:keys.isEmpty()?List.of(false):List.of(false,true)){
            String hash=cloneData(s,first.tables());
            if(digest!=null)assertEquals(digest,hash);
            digest=hash;
            var side=M.createObjectNode().put("dataSha256",digest);
            IndexExperimentIT.inspect(s,side,List.of(),first.tables().contains("covered"));
            if(installed)for(String key:keys)s.execute(IndexLabFixture.install(key));
            s.execute("ANALYZE TABLE "+String.join(",",first.tables()));
            IndexExperimentIT.inspect(s,side,installed?keys:List.of(),first.tables().contains("covered"));
            for(var f:group)try(var reader=DriverManager.getConnection(url,"reader","fixture-pass")){
                assertEquals(first.tables(),f.tables());
                var choice=IndexAdmission.issue(reader,f.id(),f.sql());
                if(!installed){
                    verify(reader,f,choice);
                    frozen.put(f.id(),choice);
                }else assertEquals(frozen.get(f.id()),choice,"UNSAFE_REWRITE");
            }
            s.execute("DROP TABLE "+String.join(",",first.tables()));
        }
    }
}
