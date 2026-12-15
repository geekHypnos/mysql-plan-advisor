package advisor.cli;

import advisor.core.*;
import advisor.workload.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Only the second SQL is supplied by the replay file. Neither file grants execution rights. */
record ReplayInput(Map<String,String> seconds) {
    static final int LIMIT=5;
    record Sample(String sql,MysqlAdvisor.PreparedAnalysis prepared) {}
    record Pair(List<Sample> samples,String rejection) {
        static Pair skip(String reason){return new Pair(List.of(),reason);}
    }
    static ReplayInput read(Path path,Set<String> imported)throws IOException{
        com.fasterxml.jackson.databind.JsonNode root;
        try(var parser=WorkloadTarget.strict(path)){root=parser.readValueAsTree();}
        if(root==null || root.size()!=2 || !root.path("version").isInt() || root.path("version").intValue()!=1
                || !root.path("templates").isObject() || root.get("templates").size()>LIMIT)
            throw new IOException("回放格式无效");
        var seconds=new HashMap<String,String>();
        for(var e:root.get("templates").properties()){
            var entry=e.getValue();
            if(!imported.contains(e.getKey()) || entry.size()!=1 || !entry.path("sql").isTextual())
                throw new IOException("回放模板无效");
            seconds.put(e.getKey(),entry.get("sql").textValue());
        }
        return new ReplayInput(Map.copyOf(seconds));
    }
    Pair admit(WorkloadRanking.Row row,WorkloadTarget profile,WorkloadSettings settings,AutomaticShape.Kind family){
        if(row.rank()>LIMIT)return Pair.skip("REPLAY_LIMIT");
        var t=row.template();
        String second=seconds.get(t.checksum());
        if(second==null)return Pair.skip("REPLAY_MISSING");
        var excluded=settings.blacklist().skipReason(t);
        if(excluded!=null)return Pair.skip(excluded);
        if(settings.blacklist().excludedSample(second))return Pair.skip("BLACKLISTED_SAMPLE");
        var pair=new ArrayList<Sample>();
        for(boolean next:new boolean[]{false,true}){
            String sql=next?second:t.sample();
            var result=profile.admitSample(t.checksum(),sql,next,false,false,settings,null,false,family);
            if(result.rejection()!=null)return Pair.skip(switch(result.rejection().code()){
                case "SAMPLE_NOT_CONFIRMED","SCHEMA_AMBIGUOUS","NO_SAMPLE","POSSIBLY_TRUNCATED"->"SAMPLE_NOT_CONFIRMED";
                default->"REPLAY_SHAPE_MISMATCH";
            });
            pair.add(new Sample(sql,result.prepared()));
        }
        if(!pair.getFirst().prepared().sameReplayShape(pair.getLast().prepared()))return Pair.skip("REPLAY_SHAPE_MISMATCH");
        return new Pair(List.copyOf(pair),null);
    }
}
