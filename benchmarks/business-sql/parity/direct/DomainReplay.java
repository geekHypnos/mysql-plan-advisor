package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.*;
import java.sql.*;
import java.util.*;

class DomainReplay {
    static final ObjectMapper JSON=new ObjectMapper();
    static final Map<String,String[]> types=Map.of(
        "t1",new String[]{"title","varchar","utf8","utf8_general_ci"},
        "t2",new String[]{"title","varchar","utf8mb4","utf8mb4_general_ci"},
        "t3",new String[]{"title","varchar","utf8","utf8_bin"},
        "t4",new String[]{"col","bit","",""},
        "t5",new String[]{"title","int","",""},
        "a.t",new String[]{"title","varchar","utf8mb4","utf8mb4_bin"},
        "b.t",new String[]{"title","int","",""});
    static JsonNode run(JsonNode spec)throws Exception{
        String sql=spec.path("sql").asText(),fault=spec.path("fault").asText(),route=spec.path("route").asText();
        boolean index=route.equals("sdk-index")||route.equals("index");
        var pending=new ArrayDeque<String>();
        for(var s:spec.path("sources")){
            String table=s.asText();pending.add("identity:"+table);
            if(fault.equals("shadow")||fault.equals("denied"))continue;
            pending.add("columns:"+table);if(index)pending.add("keys:"+table);
        }
        var c=SessionReplay.proxy(Connection.class,(obj,m,argv)->{
            String prepared=switch(m.getName()){case "createStatement"->null;case "prepareStatement"->(String)argv[0];default->throw new AssertionError(m);};
            var binds=new TreeMap<Integer,String>();
            return SessionReplay.proxy(PreparedStatement.class,(st,op,a)->{
                switch(op.getName()){
                    case "close":return null;case "setString":binds.put((Integer)a[0],(String)a[1]);return null;
                    case "executeQuery":break;default:throw new AssertionError(op);
                }
                String[] next=pending.remove().split(":"),names=next[1].split("\\.");String t=names[names.length-1];
                String schema=names.length==2?names[0]:null;var dom=types.get(next[1]);if(dom==null)throw new AssertionError(next[1]);
                if(next[0].equals("identity")){
                    if(prepared!=null||!a[0].equals("SHOW CREATE TABLE `"+next[1].replace(".","`.`")+"`"))throw new AssertionError();
                    if(fault.equals("denied"))throw new SQLException("PRIVATE_FAILURE","42000",1142);
                    String ddl=(fault.equals("shadow")?"CREATE TEMPORARY TABLE ":"CREATE TABLE ")+t+"(id INT,"+dom[0]+" "+
                        (dom[1].equals("varchar")?"VARCHAR(255)":dom[1])+") ENGINE=InnoDB";
                    return SessionReplay.rows(new String[]{"Table","Create Table"},new String[]{t,ddl});
                }
                if(!Objects.equals(binds.get(1),schema)||!Objects.equals(binds.get(3),schema)||!t.equals(binds.get(2))||!t.equals(binds.get(4))||binds.size()!=4||
                   !prepared.contains("CAST(CONVERT(table_schema USING utf8mb4) AS BINARY)")||!prepared.contains("CAST(CONVERT(table_name USING utf8mb4) AS BINARY)"))throw new AssertionError(binds);
                if(next[0].equals("keys") && prepared.startsWith("SELECT index_name,column_name,sub_part,collation FROM information_schema.statistics"))
                    return SessionReplay.rows(new String[]{"key","col","sub","dir"});
                if(!next[0].equals("columns")||!prepared.startsWith("SELECT column_name,data_type,is_nullable")||!prepared.contains(" FROM information_schema.columns c WHERE "))throw new AssertionError(prepared);
                String[] labels=new String[index?14:5];Arrays.setAll(labels,i->"c"+i);
                var id=new String[labels.length];id[0]="id";id[1]="int";id[2]="NO";
                if(index){id[12]="Dynamic";id[13]="16384";}
                var key=id.clone();key[0]=dom[0];key[1]=dom[1];key[2]="YES";
                if(dom[1].equals("varchar")){
                    if(index){key[3]="255";key[4]=dom[2].equals("utf8")?"765":"1020";}
                    key[index?10:3]=dom[2];key[index?11:4]=dom[3];
                }
                return SessionReplay.rows(labels,id,key);
            });
        });
        var sdk=new MysqlAdvisor();var out=JSON.createObjectNode();var hits=out.putArray("findings");var keys=out.putArray("candidates");
        try{
            if(index){
                var r=route.equals("sdk-index")?sdk.reviewQueryIndexes(c,sql,AnalyzeOptions.DEFAULT):sdk.prepareWorkloadQueryIndexes(sql,AnalyzeOptions.DEFAULT).inspect(c);
                for(var f:r.findings())WorkloadOnline.appendMetadataFinding(hits,f,ReviewLimits.DEFAULT);
                for(var k:r.indexCandidates())keys.add(k.table()+":"+String.join(",",k.columns()));
                out.put("confirmed",r.warnings().isEmpty());
            }else{
                var audit=sdk.prepareLocalComparisons(sql);
                for(var f:audit.inspect(c))WorkloadOnline.appendMetadataFinding(hits,f,ReviewLimits.DEFAULT);
                out.put("confirmed",true);
            }
        }catch(IllegalArgumentException refused){if(fault.isEmpty())throw refused;out.put("confirmed",false);}
        if(!pending.isEmpty())throw new AssertionError(pending);
        SoarRulePolicy.apply(out,List.of());return out;
    }
    public static void main(String[] args)throws Exception{
        for(var spec:JSON.readTree(System.in))System.out.println(run(spec));
    }
}
