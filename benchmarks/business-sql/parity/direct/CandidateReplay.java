package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.*;
import java.sql.*;
import java.util.*;

// Only the three read-only dictionary requests per admitted source are permitted.
// Exercise the same prepared operation as workload, not a hand-built list of candidates.
public class CandidateReplay {
    static JsonNode run(JsonNode fixture)throws Exception{
        var json=new ObjectMapper();
        var pending=new ArrayDeque<String>();
        for(var t:fixture.path("sources"))for(String step:fixture.has("missing")?List.of("identity"):List.of("identity","columns","keys"))
            pending.add(step+":"+t.asText());
        var conn=SessionReplay.proxy(Connection.class,(obj,op,args)->{
            String prepared=switch(op.getName()){
                case "prepareStatement"->(String)args[0];case "createStatement"->null;default->throw new AssertionError(op);
            };
            var binds=new HashMap<Integer,String>();
            return SessionReplay.proxy(PreparedStatement.class,(stmt,m,a)->{
                switch(m.getName()){
                    case "close":return null;case "setString":binds.put((int)a[0],(String)a[1]);return null;
                    case "executeQuery":break;default:throw new AssertionError(m);
                }
                String[] target=pending.remove().split(":");String t=target[1];
                if(prepared==null){
                    if(!target[0].equals("identity") || !a[0].equals("SHOW CREATE TABLE `"+t+"`"))throw new AssertionError(a[0]);
                    if(fixture.has("missing"))throw new SQLException("private denied","42000",1142);
                    return SessionReplay.rows(new String[]{"table","definition"},new String[]{t,"CREATE TABLE "+t+" (a INT,b INT,k VARCHAR(64)) ENGINE=InnoDB"});
                }
                if(binds.size()!=4 || binds.get(1)!=null || binds.get(3)!=null || !t.equals(binds.get(2)) || !t.equals(binds.get(4)))throw new AssertionError(binds);
                if(target[0].equals("keys") && prepared.startsWith("SELECT index_name,column_name,sub_part,collation FROM information_schema.statistics"))
                    return SessionReplay.rows(new String[]{"key","col","sub","dir"});
                if(!target[0].equals("columns") || !prepared.startsWith("SELECT column_name,data_type,is_nullable,") || !prepared.contains(" FROM information_schema.columns c WHERE "))throw new AssertionError(prepared);
                var labels=new String[14];Arrays.setAll(labels,i->"c"+i);
                List<String[]> rows=new ArrayList<>();
                for(String col:fixture.has("suffixes")?List.of("a","b","k","c"):List.of("a","b","k")){
                    var row=new String[14];row[0]=col;row[1]=col.equals("k")?"varchar":"int";row[2]="YES";
                    if(col.equals("k")){row[3]="64";row[4]="256";row[10]="utf8mb4";row[11]="utf8mb4_bin";}
                    row[12]="Dynamic";row[13]="16384";rows.add(row);
                }
                return SessionReplay.rows(labels,rows.toArray(String[][]::new));
            });
        });
        var sdk=new MysqlAdvisor();String sql=fixture.path("sql").asText();
        var prepared=fixture.path("write").asBoolean()?sdk.prepareWorkloadWriteIndexes(sql,AnalyzeOptions.DEFAULT):
            sdk.prepareWorkloadQueryIndexes(sql,fixture.has("suffixes")?WorkloadSettings.DEFAULT.withFixedIndexPolicy(true).index():AnalyzeOptions.DEFAULT);
        var r=prepared.inspect(conn);if(!pending.isEmpty())throw new AssertionError(pending);
        var out=json.createArrayNode();
        if(fixture.has("diagnostic")){
            var summary=json.createObjectNode().put("metadataUnavailable",!r.warnings().isEmpty());
            var seen=summary.putArray("hits");
            for(var finding:r.findings())if(fixture.path("diagnostic").asText().equals(finding.code()))
                WorkloadOnline.appendMetadataFinding(seen,finding,ReviewLimits.DEFAULT);
            return summary;
        }
        if(fixture.has("sourceBindings") || fixture.has("suffixes")){
            // Feed the bound candidates through the same catalog formatter as workload.
            var dict=SessionReplay.proxy(Connection.class,(o,m,a)->{
                if(!m.getName().equals("createStatement"))throw new AssertionError(m);
                return SessionReplay.proxy(Statement.class,(st,op,args)->{
                    if(op.getName().equals("close"))return null;
                    if(!op.getName().equals("executeQuery"))throw new AssertionError(op);
                    return switch((String)args[0]){
                        case "SHOW CREATE TABLE `fixture`.`t`" -> SessionReplay.rows(new String[]{"Table","Create Table"},new String[]{"t","CREATE TABLE t (a INT,b INT,k VARCHAR(64))"});
                        case "SHOW INDEX FROM `fixture`.`t`" -> SessionReplay.rows(new String[]{"Key_name"});
                        default -> throw new AssertionError(args[0]);
                    };
                });
            });
            var item=json.createObjectNode();
            WorkloadIndexAdvice.catalog(item,dict,"fixture",r.indexCandidates(),"idx_");
            if(fixture.has("suffixes")){
                var result=json.createObjectNode();
                result.set("advice",item.path("catalogIndexAdvice"));result.set("omissions",json.valueToTree(r.indexSuffixOmissions()));
                return result;
            }
            return item.path("catalogIndexAdvice");
        }
        for(var c:r.indexCandidates())out.add(c.table()+":"+String.join(",",c.columns()));
        return out;
    }
    public static void main(String[] args)throws Exception{
        var json=new ObjectMapper();
        for(var fixture:json.readTree(System.in)){
            var row=json.createObjectNode().put("case",fixture.path("case").asText());
            row.set(fixture.has("diagnostic")?"diagnostic":"candidates",run(fixture));System.out.println(row);
        }
    }
}
