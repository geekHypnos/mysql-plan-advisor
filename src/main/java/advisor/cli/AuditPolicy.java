package advisor.cli;

import advisor.workload.SlowLog;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Data only: no regular expressions, dynamic class names, scripts, URLs or recursive local actions. */
record AuditPolicy(String hash,List<Rule> rules){
    record Rule(String id,List<String> all,String control,boolean block){}
    static final AuditPolicy NONE=new AuditPolicy("DEFAULT",List.of());
    static final Set<String> BUILTIN=registered();
    private static Set<String> registered(){
        var rules=new Properties();
        try(var in=AuditPolicy.class.getResourceAsStream("fixed-severity.properties")){rules.load(in);}
        catch(IOException error){throw new ExceptionInInitializerError(error);}
        return Set.copyOf(rules.stringPropertyNames());
    }
    private static void require(boolean condition){if(!condition)throw new IllegalArgumentException("策略格式错误");}
    static AuditPolicy read(Path path)throws IOException{
        if(path==null)return NONE;
        require(Files.size(path)<=65536);
        var doc=SlowLogCommand.readSnapshot(path);
        require(doc.size()==2 && doc.path("version").isInt() && doc.path("version").asInt()==1 &&
                doc.path("rules").isArray() && doc.path("rules").size()<=64);
        var rules=new ArrayList<Rule>();
        var names=new HashSet<String>();
        for(var row:doc.path("rules")){
            String id=row.path("id").asText();
            require(row.isObject() && id.matches("LOCAL[.][A-Z][A-Z0-9_]{0,31}") && names.add(id) && row.path("block").isBoolean());
            var all=new ArrayList<String>();
            if(row.has("all")){
                require(row.path("all").isArray() && row.path("all").size()<=16);
                for(var code:row.get("all")){
                    require(BUILTIN.contains(code.asText()) && !all.contains(code.asText()));
                    all.add(code.asText());
                }
            }
            String family=null;
            if(row.has("control")){
                family=row.path("control").asText();
                require(Set.of("BeginTransactionStmt","CommitStmt","RollbackStmt","UnlockTablesStmt","KillStmt").contains(family));
            }
            require(row.size()==2+(row.has("all")?1:0)+(family!=null?1:0) && (family!=null||!all.isEmpty()));
            rules.add(new Rule(id,List.copyOf(all),family,row.path("block").asBoolean()));
        }
        return new AuditPolicy(SlowLog.hash(doc.toString()),List.copyOf(rules));
    }
    boolean apply(ObjectNode result,List<ObjectNode> additions){
        boolean block=false;
        var raw=new HashMap<String,JsonNode>();
        for(var f:result.path("findings"))raw.putIfAbsent(f.path("code").asText(),f.path("locations"));
        for(var rule:rules){
            if(!raw.keySet().containsAll(rule.all) || rule.control!=null && !rule.control.equals(result.at("/control/family").asText()))continue;
            var local=JsonNodeFactory.instance.objectNode().put("code",rule.id).put("block",rule.block);
            var locations=local.putArray("locations");
            for(String code:rule.all)for(var loc:raw.get(code))locations.add(loc);
            if(rule.control!=null)locations.addObject().put("source","example.query").put("metric","control").set("span",result.at("/control/span"));
            additions.add(local);
            block|=rule.block;
        }
        return block;
    }
}
