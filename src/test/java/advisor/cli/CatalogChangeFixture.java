package advisor.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.Path;
import java.sql.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Run the real command with an admin rename between two catalog reads. Never inject a result or exception. */
public final class CatalogChangeFixture {
    private CatalogChangeFixture(){}
    private static Object invoke(Object receiver,Method method,Object[] args)throws Throwable{
        try{return method.invoke(receiver,args);}catch(InvocationTargetException e){throw e.getCause();}
    }

    public static ObjectNode run(Path dir,Statement admin)throws Exception{
        admin.execute("CREATE TABLE aa_race(k INT,KEY ix_k(k))");
        admin.execute("CREATE TABLE bb_stable(a INT,b INT,KEY ix_a(a),KEY ix_ab(a,b))");
        var errno=new AtomicInteger();
        var renames=new AtomicInteger();
        var out=new StringWriter();
        var err=new StringWriter();
        var code=Main.run(new String[]{"workload","--mode","analyze","--isolated-readonly","--password-stdin",
                        "--target-profile",dir.resolve("profile.json").toString(),"--digest",dir.resolve("input.json").toString(),
                        "--soar-schema-index-page","2","--format","json"},
                new StringReader("fixture-pass\n"),new PrintWriter(out,true),new PrintWriter(err,true),(url,user,password)->{
            var db=DriverManager.getConnection(url,user,password);
            return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(c,method,args)->{
                Object value=invoke(db,method,args);
                if(!method.getName().equals("createStatement"))return value;
                return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{Statement.class},(s,op,params)->{
                    if(op.getName().equals("executeQuery") && "SHOW INDEX FROM `fixture`.`aa_race`".equals(params[0])){
                        admin.execute("RENAME TABLE aa_race TO zz_after_page");
                        renames.incrementAndGet();
                        try{return invoke(value,op,params);}
                        catch(SQLException failure){errno.set(failure.getErrorCode());throw failure;}
                    }
                    return invoke(value,op,params);
                });
            });
        });
        assertEquals(1,code);
        assertEquals(1,renames.get());
        assertEquals(1146,errno.get());
        var root=new ObjectMapper().readTree(out.toString());
        assertEquals("ANALYZE_ONLY",root.at("/items/0/verification/reasonCode").asText());
        var page=root.required("schemaIndexReview");
        assertEquals("PARTIAL",page.required("reasonCode").asText());
        assertTrue(page.required("hasReadErrors").asBoolean());
        assertFalse(page.required("executedDdl").asBoolean(true));
        assertEquals(2,page.required("inspectedTableCount").asInt());
        assertEquals(1,page.required("failedTableCount").asInt());
        assertEquals(1,page.required("completeTableCount").asInt());
        assertEquals("bb_stable",page.required("nextAfter").asText());
        assertEquals("fixture.aa_race",page.at("/tables/0/table").asText());
        assertEquals("ERR.003",page.at("/tables/0/upstreamCode").asText());
        assertEquals("INDEX_READ_FAILED",page.at("/tables/0/reasonCode").asText());
        assertEquals("COMPLETE",page.at("/tables/1/reasonCode").asText());
        assertEquals("ix_a",page.at("/tables/1/overlaps/0/shorter").asText());
        assertFalse(page.toString().contains("zz_after_page"));
        var record=new ObjectMapper().createObjectNode().put("driver","IN_PROCESS_CLI_ADMIN_RENAME")
                .put("observedMysqlErrno",errno.get()).put("exitCode",code);
        record.set("page",page);
        return record;
    }
}
