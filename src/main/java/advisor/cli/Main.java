package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import picocli.CommandLine;
import picocli.CommandLine.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.concurrent.Callable;

public final class Main {
    @FunctionalInterface interface Connector {Connection open(String url,String user,String password) throws SQLException;}
    public static void main(String[] args) {
        System.exit(run(args,new InputStreamReader(System.in,StandardCharsets.UTF_8),new PrintWriter(System.out,true,StandardCharsets.UTF_8),
            new PrintWriter(System.err,true,StandardCharsets.UTF_8),Main::connect));
    }
    private static Connection connect(String url,String user,String password)throws SQLException{
        var properties=new java.util.Properties();
        properties.setProperty("user",user);properties.setProperty("password",password);
        properties.setProperty("connectTimeout","5000");
        // Query duration is controlled by verify; no shorter fixed socket deadline.
        return DriverManager.getConnection(url,properties);
    }
    static int run(String[] args,Reader in,PrintWriter out,PrintWriter err,Connector connector){
        var cli=new CommandLine(new Root()).addSubcommand("serve",new AdvisorService.CommandLineEntry(connector,out,err)).addSubcommand("watch",new WatchCommand(out,err)).addSubcommand("audit",new AuditCommand(out,err)).addSubcommand("slowlog",new SlowLogCommand(out,err)).addSubcommand("workload",new WorkloadCommand(in,out,err,connector)).addSubcommand("analyze",new Analyze(in,out,connector)).addSubcommand("compare",new Compare(in,out,err,connector)).addSubcommand("inspect",new Inspect(out)).addSubcommand("verify",new Verify(in,out,connector));
        cli.setOut(out).setErr(err);
        cli.setParameterExceptionHandler((e,a)->{err.println("参数错误；使用子命令 --help 查看用法。");return 2;});
        cli.setExecutionExceptionHandler((e,c,p)->{err.println(e instanceof UnboundParameterException ? e.getMessage() : e instanceof SQLTimeoutException || e instanceof SQLException se && se.getErrorCode()==3024?"验证超时；服务端是否停止尚未确认。":e instanceof SQLException?"数据库请求失败。":"分析失败：请检查输入。");return 1;});
        return cli.execute(args);
    }
    @Command(name="mysql-advisor",mixinStandardHelpOptions=true)
    static class Root {}
    enum Format { text,json }
    static abstract class Online {
        @Option(names="--url",required=true) String url;
        @Option(names="--user",required=true) String user;
        @Option(names="--sql-file",required=true) Path file;
        @Option(names="--password-stdin",required=true) boolean stdin;
        @Option(names="--format",defaultValue="text") Format format;
        final Reader in;final PrintWriter out;final Connector connector;
        Online(Reader in,PrintWriter out,Connector connector){this.in=in;this.out=out;this.connector=connector;}
        Connection open() throws SQLException {
            if(!url.matches("jdbc:mysql://[A-Za-z0-9.\\-:\\[\\]]+/[A-Za-z0-9_]+")) throw new IllegalArgumentException("Expected plain MySQL URL");

                try {
                    String pw=new BufferedReader(in).readLine();
                    if(pw==null) throw new EOFException();
                    return connector.open(url,user,pw);
                }catch(IOException e){throw new SQLException("Cannot read password",e);}
        }
    }
    @Command(name="analyze",mixinStandardHelpOptions=true)
    static class Analyze extends Online implements Callable<Integer> {
        Analyze(Reader in,PrintWriter out,Connector connector){super(in,out,connector);}
        public Integer call() throws Exception {
            var r=new MysqlAdvisor().analyzeOwned(this::open,Files.readString(file),AnalyzeOptions.DEFAULT);
            print(r,format,out);
            return 0;
        }
    }
    @Command(name="compare",mixinStandardHelpOptions=true,description="在隔离 InnoDB 上自动诊断、改写和对照实测单表按年分组计数。")
    static class Compare extends Online implements Callable<Integer> {
        @Option(names="--isolated-readonly",required=true,description="确认目标是隔离副本并使用只读账号") boolean confirmed;
        @Option(names="--auto-shape",description="隔离比较的可选形态：rows/group/join/semi/page/join3/self/outer/exists/group2/page2/joinKeys/semiKeys/groupFilter/orKeys/yearCount") AutomaticShape.Kind family;
        @Option(names="--auto-optimize",description="实测受限候选；新业务形态用 --save-json 私存 SQL。") boolean automatic;
        @Option(names="--save-json",description="将本次完整证据保存到新文件（不覆盖）") Path save;
        @Option(names="--index-schema",description="只读副本库，与 --expect-index 同用；两轮 A/C 36 次或四格 72 次样本，另有预检和计数，共 120 秒") String replica;
        @Option(names="--expect-index",description="已安装的新增索引名；不执行 DDL，仅比较结果，不证明数据集相同") String index;
        final PrintWriter err;
        Compare(Reader in,PrintWriter out,PrintWriter err,Connector connector){super(in,out,connector);this.err=err;}
        public Integer call() throws Exception {
            if(replica!=null || index!=null)return DualIndexComparison.run(this);
            if(!confirmed)throw new IllegalArgumentException();
            if(family!=null && !automatic)return 2;
            String sql=Files.readString(file);
            if(!automatic)sql=sql.strip().replaceFirst(";\\s*$","").strip();
            if(automatic)return AutomaticComparison.single(sql,url,user,this::open,out,format,save,family==null?AutomaticShape.Kind.rows:family);
            GroupedYearComparison.table(sql);
            try(var c=open()){
                var r=GroupedYearComparison.compare(c,sql);
                if(save!=null)Files.writeString(save,new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(r),StandardOpenOption.CREATE_NEW);
                if(format==Format.json)out.println(new ObjectMapper().writeValueAsString(r));
                else{
                    print(new AnalysisReport(r.diagnosis().findings(),r.diagnosis().indexCandidates(),java.util.List.of(),r.diagnosis().warnings(),r.diagnosis().indexSuffixOmissions()),format,out);
                    out.println(GroupedYearComparison.COUNTER_TEXT);
                    for(var side:java.util.List.of(r.original(),r.optimized())){
                        out.println((side==r.original()?"原 SQL：":"优化 SQL：")+side.sql());
                        out.printf("执行计划：%s；实际检查 %s 行；服务端耗时 %s ms（中位数）%n",side.accessPlan(),side.medianRowsExamined()==null?"未知":side.medianRowsExamined(),side.medianServerMs()==null?"未知":side.medianServerMs());
                        var cts=side.counters();
                        GroupedYearComparison.printCounters(out,cts.rowsExaminedSamples(),cts.serverMsSamples(),r.measuredPairs(),cts.reasons().toString());
                    }
                    out.printf("同一快照，逐行比较分组键和计数（忽略行序）；%d 组，%d 对计时：%s%n",r.groups(),r.measuredPairs(),r.verdict());
                    if(r.measuredSpeedup()!=null)out.printf("原耗时 / 改写耗时 = %.2f 倍（仅本次数据与环境）。%n",r.measuredSpeedup());
                }
                return r.equalResults()?0:1;
            }
        }
    }
    @Command(name="verify",mixinStandardHelpOptions=true,description="在隔离只读库实际执行 SELECT 并报告 TREE。")
    static class Verify extends Online implements Callable<Integer> {
        @Option(names="--timeout",defaultValue="3s",description="正整数毫秒或秒，例如 500ms、3s") String timeout;
        Verify(Reader in,PrintWriter out,Connector connector){super(in,out,connector);}
        public Integer call() throws Exception {
            if(!timeout.matches("[1-9][0-9]*(ms|s)"))throw new IllegalArgumentException("Invalid timeout");
            boolean ms=timeout.endsWith("ms");
            long limit=Math.multiplyExact(Long.parseLong(timeout.substring(0,timeout.length()-(ms?2:1))),ms?1L:1000L);
            var defaults=VerifyOptions.DEFAULT;
            var options=new VerifyOptions(defaults.divergenceFactor(),defaults.hotInclusiveMs(),defaults.hotLoops(),limit);
            var r=new MysqlAdvisor().explainAnalyze(this::open,Files.readString(file),options);
            var root=render(r.plan().root());
            if(format==Format.json)out.println(new ObjectMapper().writeValueAsString(java.util.Map.of("plan",java.util.Map.of("root",root),"findings",r.findings())));
            else {
                printTree(r.plan().root(),out);
                print(new AnalysisReport(r.findings(),java.util.List.of(),java.util.List.of(),java.util.List.of()),format,out);
            }
            out.flush();return 0;
        }
        private static java.util.Map<String,Object> render(RuntimePlan.Node n){
            var v=new java.util.LinkedHashMap<String,Object>();
            v.put("path",n.path());v.put("operation",n.operation());v.put("neverExecuted",n.neverExecuted());
            n.estimatedRowsPerLoop().ifPresent(x->v.put("estimatedRowsPerLoop",x));
            n.actualRowsPerLoop().ifPresent(x->v.put("actualRowsPerLoop",x));
            n.firstRowMsPerLoop().ifPresent(x->v.put("firstRowMsPerLoop",x));
            n.inclusiveMsPerLoop().ifPresent(x->v.put("inclusiveMsPerLoop",x));n.loops().ifPresent(x->v.put("loops",x));
            v.put("children",n.children().stream().map(Verify::render).toList());return v;
        }
        private static void printTree(RuntimePlan.Node n,PrintWriter out){
            out.printf("%s %s %s%n",n.path(),n.operation(),n.neverExecuted()?"never executed":
                "rows/loop="+n.actualRowsPerLoop().map(String::valueOf).orElse("?")+" loops="+n.loops().map(String::valueOf).orElse("?")+
                " inclusive ms/loop="+n.inclusiveMsPerLoop().map(String::valueOf).orElse("?"));
            n.children().forEach(child->printTree(child,out));
        }
    }
    @Command(name="inspect",mixinStandardHelpOptions=true)
    static class Inspect implements Callable<Integer> {
        @Option(names="--sql-file",required=true) Path sql;
        @Option(names="--explain-file",required=true) Path plan;
        @Option(names="--format",defaultValue="text") Format format;
        final PrintWriter out;
        Inspect(PrintWriter out){this.out=out;}
        public Integer call() throws Exception {
            print(new MysqlAdvisor().analyzeExplain(Files.readString(sql),Files.readString(plan)),format,out);
            return 0;
        }
    }
    static void print(AnalysisReport r,Format format,PrintWriter out) throws IOException {
            if(format==Format.json) out.println(new ObjectMapper().writeValueAsString(r));
            else {
                out.println("诊断数："+r.findings().size());
                for(var f:r.findings()){
                    out.printf("[%s] %s：%s%n",f.severity(),f.code(),f.message());
                    for(var e:f.evidence())out.printf("  %s %s=%s (%s)%n",e.path()!=null?e.path():e.span(),e.metric(),e.value(),e.unit());
                    out.println("  建议："+f.recommendation());
                }
                for(var omission:r.indexSuffixOmissions())out.printf("查询块 %d 未追加 %s 索引列：%s%n",omission.queryBlock(),omission.clause(),omission.reasonCode());
                for(var c:r.indexCandidates())out.printf("候选索引 %s(%s)：%s。%s%n",c.table(),c.displayColumns(),c.reason(),c.validation());
                for(var c:r.rewriteCandidates())out.printf("[%s] %s (block=%d, span=%s)%n%s%n前提：%s%n验证：%s%n",c.status(),c.ruleCode(),c.blockId(),c.sourceSpan(),c.candidateSql(),String.join("；",c.preconditions()),String.join("；",c.validationSteps()));
                for(var w:r.warnings())out.println("提示："+w);
            }
            out.flush();
    }
}
