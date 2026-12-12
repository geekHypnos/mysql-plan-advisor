package advisor.cli;

import advisor.workload.*;
import com.fasterxml.jackson.databind.*;
import picocli.CommandLine.*;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.Callable;

@Command(name="slowlog",mixinStandardHelpOptions=true,description="离线流式导入 MySQL FILE 慢日志。默认只输出脱敏聚合 JSON。")
final class SlowLogCommand implements Callable<Integer> {
    @Option(names="--file",required=true,description="可重复指定轮转文件。") List<Path> files;
    @Option(names="--baseline",description="已保存的同口径公开 JSON 窗口，不修改历史文件。") Path baseline;
    @Option(names="--min-calls",defaultValue="10") int minimum;
    @Option(names="--change-pct",defaultValue="20") int threshold;
    @Option(names="--from") String from;
    @Option(names="--until") String until;
    @Option(names="--user") String user;
    @Option(names="--schema") String schema;
    @Option(names="--private-digest",description="含原始 SQL 的私有新文件；禁止覆盖。") Path privateFile;
    private final PrintWriter out,err;
    SlowLogCommand(PrintWriter out,PrintWriter err){this.out=out;this.err=err;}
    static final ObjectMapper JSON=new ObjectMapper();
    static JsonNode readSnapshot(Path path)throws IOException{
        try(var in=Files.newInputStream(path)){
            int limit=16*1024*1024;
            var data=in.readNBytes(limit+1);
            if(data.length>limit)throw new IOException();
            var doc=JSON.reader().with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(data);
            if(doc==null||!doc.isObject())throw new IOException();
            return doc;
        }
    }
    public Integer call(){
        try{
            var source=new SlowLog(new SlowLog.Filter(user,schema,from==null?null:Instant.parse(from),until==null?null:Instant.parse(until)));
            var seen=new HashSet<Path>();
            for(var f:files){
                if(!Files.isRegularFile(f)||!seen.add(f.toRealPath()))throw new IllegalArgumentException();
                source.read(f);
            }
            var publicReport=source.report(false);
            if(baseline!=null){
                var previous=readSnapshot(baseline);
                var changes=WorkloadTrend.compare(previous,publicReport,minimum,threshold);
                publicReport.set("trend",changes);
                publicReport.put("baselineFrom",previous.path("from").asText()).put("minCalls",minimum).put("changePct",threshold);
            }
            if(privateFile!=null){
                byte[] bytes=JSON.writeValueAsBytes(source.report(true));
                PtDigestReader.read(new ByteArrayInputStream(bytes));
                try(var c=Files.newByteChannel(privateFile,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE),
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))){
                    var data=java.nio.ByteBuffer.wrap(bytes);while(data.hasRemaining())c.write(data);
                }
            }
            out.println(JSON.writeValueAsString(publicReport));
            return 0;
        }catch(FileAlreadyExistsException exists){err.println("目标文件已存在，不覆盖。");return 2;}
        catch(IOException|DateTimeException|IllegalArgumentException failure){
            err.println("慢日志输入、同口径基线、UTC 时间窗或私有报告无效；检查文件、重复输入及 8 MiB 报告限制。");return 2;
        }
    }
}
