package advisor.cli;

import advisor.workload.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.channels.Channels;
import picocli.CommandLine.*;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.Callable;

@Command(name="workload",mixinStandardHelpOptions=true,description="按导入报告中的累计耗时排序并逐条审核；默认无 JDBC。")
final class WorkloadCommand implements Callable<Integer>{
    @Option(names="--digest",required=true) Path input;
    @Option(names="--top",defaultValue="10") int top;
    @Option(names="--format",defaultValue="text") Main.Format format;
    @Option(names="--max-fingerprint-bytes",defaultValue="2048") int fingerprintLimit;
    enum Mode {offline,analyze,compare}
    @Option(names="--mode",defaultValue="offline") Mode mode;
    @Option(names="--target-profile") Path profile;
    @Option(names="--password-stdin") boolean passwordStdin;
    @Option(names="--isolated-readonly") boolean isolated;
    @Option(names="--include-sql") boolean include;
    @Option(names="--private-report") Path privatePath;
    private final PrintWriter out,err;
    private final Reader in;private final Main.Connector connector;
    WorkloadCommand(Reader in,PrintWriter out,PrintWriter err,Main.Connector connector){this.in=in;this.out=out;this.err=err;this.connector=connector;}
    public Integer call() throws Exception{
        if(top<1||top>100){err.println("--top 必须在 1–100 之间");return 2;}
        if(fingerprintLimit<0){err.println("指纹长度阈值不得为负");return 2;}
        boolean online=mode!=Mode.offline;
        if(online!=(profile!=null) || online!=passwordStdin || online!=isolated || include!=(privatePath!=null) || include&&!online){
            err.println("在线模式需要 --target-profile、--password-stdin 和 --isolated-readonly；完整 SQL 只写入指定的新私有报告。");return 2;
        }
        PtDigestReader.Digest digest;
        try(var stream=Files.newInputStream(input)){digest=PtDigestReader.read(stream);}
        catch(IOException e){err.println(e.getMessage()!=null && e.getMessage().startsWith("无效的 pt-query-digest")?e.getMessage():"无法读取指定报告");return 2;}
        var ranking=WorkloadRanking.top(digest,top);var json=new ObjectMapper();
        ObjectNode result=json.valueToTree(new WorkloadAnalyzer(fingerprintLimit).offline(ranking));
        result.put("selectedCount",ranking.rows().size()).put("sourceFormat","pt-query-digest JSON (fingerprint)");
        var classIndex=new java.util.HashMap<String,Integer>();
        for(int i=0;i<digest.classes().size();i++)classIndex.put(digest.classes().get(i).checksum(),i);
        int exit=0;
        for(int i=0;i<ranking.rows().size();i++){
            var row=ranking.rows().get(i).template();ObjectNode item=(ObjectNode)result.path("items").get(i);
            item.put("sourceClassPath","$.classes["+classIndex.get(row.checksum())+"]");
            item.put("sampleSource",row.sample()==null?"NONE":"example.query");
            item.put("firstSeen",row.firstSeen());item.put("lastSeen",row.lastSeen());
        }
        if(online){
            WorkloadTarget target;
            try{target=WorkloadTarget.read(profile);}catch(IOException|IllegalArgumentException invalid){err.println("目标配置或样本证明无效");return 2;}
            String password=new BufferedReader(in).readLine();if(password==null){err.println("未读到连接密码");return 2;}
            try(var channel=include?Files.newByteChannel(privatePath,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))):null){
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(120);
                exit=WorkloadOnline.run(result,ranking,target,()->connector.open(target.url(),target.user(),password),mode==Mode.compare,include,end);
                if(include){
                    annotateCounts(result);
                    try(var writer=Channels.newWriter(channel,StandardCharsets.UTF_8)){json.writeValue(writer,result);}
                    result.path("items").forEach(n->((ObjectNode)n).remove("_private"));
                }
            }catch(FileAlreadyExistsException exists){err.println("私有报告已存在，不覆盖");return 2;}
        }
        annotateCounts(result);
        if(format==Main.Format.json)out.println(json.writeValueAsString(result));
        else print(result,out);
        return exit;
    }
    static void annotateCounts(ObjectNode report){
        var items=report.withArray("items");int diagnosed=0,candidate=0,compared=0,measured=0;
        for(var item:items){
            if(!item.path("findings").isEmpty())diagnosed++;
            if(!item.path("candidates").isEmpty())candidate++;
            if(item.at("/measurement/equalResults").isBoolean())compared++;
            if("MEASURED".equals(item.at("/verification/reasonCode").asText()))measured++;
        }
        report.putObject("coverage").put("selectedDenominator",items.size()).put("withFinding",diagnosed)
                .put("withCandidate",candidate).put("resultCompared",compared).put("equalWithCompleteCounters",measured);
    }
    static void print(JsonNode r,PrintWriter out){
        out.printf("已导入 %d 类，按累计耗时列前 %d；占比分母 %s 秒（%s）。%n",r.path("importedCount").asInt(),r.path("items").size(),
                r.path("denominatorSeconds").asText(),"REPORT".equals(r.path("denominatorScope").asText())?"报告总量":"已导入类之和");
        var coverage=r.path("coverage");
        if(coverage.isObject())out.printf("以入选 %d 条为分母：有诊断发现 %d，有候选 %d，完成结果比对 %d，一致且计数完整 %d。%n",
                coverage.path("selectedDenominator").asInt(),coverage.path("withFinding").asInt(),coverage.path("withCandidate").asInt(),
                coverage.path("resultCompared").asInt(),coverage.path("equalWithCompleteCounters").asInt());
        for(var item:r.path("items")){
            out.printf("#%d %s：%s 次，累计 %s 秒，平均 %s ms，占比 %s%%。%n",item.path("rank").asInt(),item.path("checksum").asText(),
                    item.path("calls").asText(),item.path("totalSeconds").asText(),item.path("meanMs").asText("未知"),item.path("sharePct").asText("未知"));
            for(String key:new String[]{"diagnosis","rewrite","verification"}){
                var s=item.path(key);
                out.printf("%s [%s] %s%n",key,s.path("reasonCode").asText(),s.path("explanation").asText());
                if(key.equals("diagnosis"))for(var f:item.path("findings"))
                    out.printf("  %s %s%s %s%n",f.path("code").asText(),f.path("message").asText(""),f.path("advice").asText(),f.path("locations"));
                if(key.equals("rewrite"))for(var c:item.path("candidates"))
                    out.printf("  %s（脱敏展示，不可直接执行）%n",c.path("maskedSql").asText());
            }
            for(var index:item.path("indexSuggestions"))out.println("索引建议（非 SQL 改写，未执行）："+index);
            if(item.has("originalPlan"))out.println("原计划："+item.get("originalPlan"));
            if(item.has("measurement")){
                var m=item.get("measurement");
                for(String side:new String[]{"before","after"}){
                    var a=m.path(side);out.printf("  %s 计划 %s；实际检查 %s 行；服务端 %s ms（中位数）。%n",
                        side,a.path("accessPlan"),a.path("rowsExaminedMedian").asText("未知"),a.path("serverMsMedian").asText("未知"));
                }
                var delta=m.path("changeAfterMinusBefore");
                out.printf("  结果多重集%s；实测 %s 对。改写后减改写前：检查行数 %s 行（%s），服务端耗时 %s ms（%s）。%n",
                        m.path("equalResults").asBoolean()?"一致":"不一致",m.path("measuredPairs").asText(),
                        delta.path("rowsExamined").asText("未知"),percent(delta.path("rowsExaminedPct")),
                        delta.path("serverMs").asText("未知"),percent(delta.path("serverMsPct")));
            }
        }
    }
    private static String percent(JsonNode n){return n.isNumber()?n.asText()+"%":"比例未知";}
}
