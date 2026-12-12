package advisor.cli;
import java.io.*;
import java.sql.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Exercise the packaged CLI while admitting only an exact dictionary/session transcript. */
class ExplainFailureReplay {
    public static void main(String[] args)throws Exception{
        String mode=args[0];var sqlCalls=new ArrayList<String>();
        var output=new StringWriter();var errors=new StringWriter();
        int exit=Main.run(new String[]{"workload","--digest",args[1],"--target-profile",args[2],"--mode","analyze","--format","json",
                "--isolated-readonly","--password-stdin"},new StringReader("fixture\n"),new PrintWriter(output,true),new PrintWriter(errors,true),(url,user,pw)->{
            if(mode.equals("unbound"))throw new AssertionError("unbound sample reached JDBC");
            return SessionReplay.proxy(Connection.class,(o,m,a)->{
                if(m.getName().equals("close"))return null;
                if(!m.getName().equals("createStatement"))throw new AssertionError(m);
                return SessionReplay.proxy(Statement.class,(s,op,b)->{
                    if(Set.of("setQueryTimeout","close").contains(op.getName()))return null;
                    String sql=(String)b[0];sqlCalls.add(sql);
                    return switch(sql){
                        case "SELECT DATABASE(), CURRENT_USER()" -> SessionReplay.rows(new String[]{"db","user"},new String[]{"fixture","reader@local"});
                        case "SHOW GRANTS FOR CURRENT_USER()" -> SessionReplay.rows(new String[]{"grant"},new String[]{"GRANT SELECT ON fixture.* TO reader@local"});
                        case "SET SESSION TRANSACTION READ ONLY","SET SESSION max_execution_time=5000" -> false;
                        case "EXPLAIN FORMAT=JSON SELECT id FROM t" -> throw new SQLException("PRIVATE_DRIVER_DETAIL","HY000",Integer.parseInt(mode));
                        default -> throw new AssertionError(sql);
                    };
                });
            });
        });
        if(output.toString().contains("PRIVATE_DRIVER_DETAIL")||errors.toString().contains("PRIVATE_DRIVER_DETAIL"))throw new AssertionError("driver error escaped");
        var mapper=new ObjectMapper();var row=mapper.readTree(output.toString()).at("/items/0");
        var observed=mapper.createObjectNode().put("exit",exit).put("requests",sqlCalls.size())
                .put("diagnosis",row.at("/diagnosis/reasonCode").asText()).put("verification",row.at("/verification/reasonCode").asText())
                .put("upstream",row.at("/diagnosis/upstreamCode").asText()).put("errno",row.at("/diagnosis/mysqlErrno").asInt(-1));
        if(row.has("originalPlan")||row.has("measurement"))throw new AssertionError("fabricated plan or execution");
        System.out.println(observed);
    }
}
