package advisor.cli;
import advisor.core.*;
import com.fasterxml.jackson.databind.*;
import java.sql.*;
import java.util.*;

class MetadataRulesReplay {
    public static void main(String[] args)throws Exception{
        var json=new ObjectMapper();var sdk=new MysqlAdvisor();
        var limits=new ReviewLimits(Map.of(ReviewLimits.Limit.LOB_COLUMNS,2));
        for(var spec:json.readTree(System.in)){
            String sql=spec.path("sql").asText(),ddl=spec.path("ddl").asText(),mode=spec.path("mode").asText();
            var reads=new ArrayList<String>();
            var c=SessionReplay.proxy(Connection.class,(obj,op,argv)->{
                if(!op.getName().equals("createStatement"))throw new AssertionError(op);
                return SessionReplay.proxy(Statement.class,(st,m,a)->{
                    if(m.getName().equals("close"))return null;
                    if(!m.getName().equals("executeQuery") || !a[0].equals("SHOW CREATE TABLE `t`") || !reads.isEmpty())throw new AssertionError(m);
                    reads.add((String)a[0]);
                    if(mode.equals("denied"))throw new SQLException("PRIVATE_ERROR","42000",1142);
                    return SessionReplay.rows(new String[]{"table","definition"},new String[]{"t",mode.equals("shadow")?ddl.replace("CREATE TABLE","CREATE TEMPORARY TABLE"):ddl});
                });
            });
            var out=json.createObjectNode();var hits=out.putArray("findings");
            try{
                var prepared=sdk.prepareWorkloadMetadata(sql,limits,spec.path("fixed").asBoolean());
                for(var f:prepared.inspect(c))WorkloadOnline.appendMetadataFinding(hits,f,limits);
                out.put("confirmed",true);
            }catch(IllegalArgumentException e){out.put("confirmed",false);}
            if(spec.has("resultingDefinition")){
                var created=out.putArray("createCodes");
                for(var f:sdk.reviewMutationSql(spec.path("resultingDefinition").asText(),limits))
                    if(f.code().equals("COL.007"))created.add(f.code());
            }
            out.put("requests",reads.size());System.out.println(out);
        }
    }
}
