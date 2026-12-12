package advisor.cli;

import advisor.workload.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import picocli.CommandLine.*;

/** One file per CI gate. No connector, no file names or literals in the JSON. */
@Command(name="audit",mixinStandardHelpOptions=true,description="单语句离线审核；仅新增命中阻断策略时退出 3。")
final class AuditCommand implements Callable<Integer>{
    @Option(names="--sql-file",required=true) Path file;
    @Option(names="--block",split=",",description="新增即阻断的固定规则编号，或 ALL。") Set<String> block=new HashSet<>();
    @Option(names="--policy") Path policy;
    @Option(names="--baseline") Path baseline;
    @Option(names="--fail-unsupported") boolean strict;
    private final PrintWriter out,err;
    private static final String FORMAT="offline-audit-v1";
    private static final ObjectMapper JSON=new ObjectMapper();
    AuditCommand(PrintWriter out,PrintWriter err){this.out=out;this.err=err;}

    static ObjectNode inspect(String sql,Set<String> codes,boolean strict,JsonNode previous,AuditPolicy policy){
        if(sql.isBlank() || sql.length()>=10000)throw new IllegalArgumentException();
        var lexer=CCJSqlParserUtil.newParser(sql);
        boolean end=false,any=false;
        for(var t=lexer.getNextToken();t.kind!=0;t=lexer.getNextToken()){
            if(end)throw new IllegalArgumentException();
            if(t.image.equals(";"))end=true;else any=true;
        }
        if(!any)throw new IllegalArgumentException();
        String id=SlowLog.hash(sql);
        var sample=new PtDigestReader.Template(id,"offline",1,BigDecimal.ZERO,sql,null,null);
        var ranked=WorkloadRanking.top(new PtDigestReader.Digest(List.of(sample),null),1);
        var audit=new WorkloadAnalyzer().offline(ranked).items().getFirst();
        var result=JSON.createObjectNode().put("format",FORMAT).put("policy",policy.hash()).put("inputSha256",id).put("executed",false)
                .put("diagnosis",audit.diagnosis().reasonCode());
        WorkloadAnalyzer.control(sql).ifPresent(c->result.set("control",JSON.valueToTree(c)));
        boolean blocked=strict && !"COMPLETED".equals(audit.diagnosis().status());
        var known=new HashSet<String>();
        if(previous!=null){
            if(!policy.hash().equals(previous.path("policy").asText())||!FORMAT.equals(previous.path("format").asText())||!previous.path("findings").isArray()
                    ||!previous.path("inputSha256").asText().matches("[A-F0-9]{64}"))throw new IllegalArgumentException();
            if(id.equals(previous.path("inputSha256").asText()))
                previous.path("findings").forEach(f->known.add(f.path("id").asText()));
        }
        int added=0;
        var findings=result.putArray("findings");
        for(var hit:audit.findings()){
            var locations=JSON.valueToTree(hit.locations());
            String key=SlowLog.hash(id+":"+hit.code()+":"+locations);
            boolean fresh=!known.contains(key);
            if(fresh){
                added++;
                if(codes.contains("ALL")||codes.contains(hit.code()))blocked=true;
            }
            findings.addObject().put("id",key).put("code",hit.code()).put("new",fresh).set("locations",locations);
        }
        var local=new ArrayList<ObjectNode>();
        policy.apply(result,local);
        for(var f:local){
            var key=SlowLog.hash(id+":"+policy.hash()+":"+f.path("code").asText());
            boolean fresh=!known.contains(key);
            if(fresh){
                added++;
                if(f.path("block").asBoolean()||codes.contains("ALL"))blocked=true;
            }
            findings.add(f.put("id",key).put("new",fresh));
        }
        return result.put("newFindings",added).put("blocked",blocked);
    }
    public Integer call(){
        try{
            if(block.stream().anyMatch(k->!k.equals("ALL")&&!AuditPolicy.BUILTIN.contains(k)))throw new IllegalArgumentException();
            if(!Files.isRegularFile(file)||Files.size(file)>40000)throw new IllegalArgumentException();
            var result=inspect(Files.readString(file),block,strict,baseline==null?null:SlowLogCommand.readSnapshot(baseline),AuditPolicy.read(policy));
            out.println(JSON.writeValueAsString(result));
            return result.path("blocked").asBoolean()?3:0;
        }catch(IOException|RuntimeException bad){
            err.println("审核输入无效：每个文件限一条 SQL，检查规则编号、长度和基线格式。");return 2;
        }
    }
}
