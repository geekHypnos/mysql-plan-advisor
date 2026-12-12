package advisor.workload;

import advisor.core.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import java.math.BigDecimal;
import java.util.*;

/** Read-only in the literal sense: this offline route has no connection API. */
public final class WorkloadAnalyzer {
    private final boolean fixedSoarReview;
    private final SoarBlacklist blacklist;
    private final String clientDelimiter;
    private final ReviewLimits limits;
    private final DdlReviewPolicy policy;
    public WorkloadAnalyzer(){this(2048);}
    public WorkloadAnalyzer(int fingerprintLimit){
        this(new ReviewLimits(Map.of(ReviewLimits.Limit.FINGERPRINT_BYTES,fingerprintLimit)),DdlReviewPolicy.DEFAULT);
    }
    public WorkloadAnalyzer(ReviewLimits limits,DdlReviewPolicy policy){
        this(limits,policy,SoarBlacklist.EMPTY);
    }
    public WorkloadAnalyzer(ReviewLimits limits,DdlReviewPolicy policy,SoarBlacklist blacklist){this(limits,policy,blacklist,false);}
    public WorkloadAnalyzer(ReviewLimits limits,DdlReviewPolicy policy,SoarBlacklist blacklist,boolean fixedSoarReview){
        this(limits,policy,blacklist,fixedSoarReview,";");
    }
    public WorkloadAnalyzer(ReviewLimits limits,DdlReviewPolicy policy,SoarBlacklist blacklist,boolean fixedSoarReview,String clientDelimiter){
        StatementRewriteSequence.validateClientDelimiter(clientDelimiter);
        this.clientDelimiter=clientDelimiter;
        this.fixedSoarReview=fixedSoarReview;this.blacklist=Objects.requireNonNull(blacklist);
        this.limits=Objects.requireNonNull(limits);this.policy=Objects.requireNonNull(policy);
    }
    private final MysqlAdvisor sdk=new MysqlAdvisor();
    public record Stage(String status,String reasonCode,String explanation){}
    public record Location(String source,Evidence.Span span,String metric,Number value,String unit){
        Location(String source,Evidence.Span span,String metric){this(source,span,metric,null,null);}
    }
    public record Observation(String code,String advice,List<Location> locations){}
    public record Item(int rank,String checksum,long calls,BigDecimal totalSeconds,BigDecimal meanMs,BigDecimal sharePct,
                       Stage diagnosis,List<Observation> findings,Stage rewrite,Stage verification){}
    public record Report(int schemaVersion,String mode,String rankingScope,int importedCount,String denominatorScope,
                         BigDecimal denominatorSeconds,List<Item> items){}
    public Report offline(WorkloadRanking.Ranking r){
        return new Report(1,"offline","IMPORTED",r.importedCount(),r.denominatorScope(),r.denominatorSeconds(),
                r.rows().stream().map(this::inspect).toList());
    }
    private static Stage skip(String code,String why){return new Stage("NOT_ATTEMPTED",code,why);}
    // The pinned parser has only fixed keywords here (plus an unsigned session ID for KILL).
    // Match the complete text: never infer this scope from a verb or discard a second statement.
    private static final java.util.regex.Pattern TERMINAL=java.util.regex.Pattern.compile(
            "(?i)\\s*(?:BEGIN|START\\s+TRANSACTION(?:\\s+WITH\\s+CONSISTENT\\s+SNAPSHOT)?|COMMIT|ROLLBACK|UNLOCK\\s+TABLES?"
            +"|KILL(?:\\s+TIDB)?(?:\\s+(?:CONNECTION|QUERY))?\\s+([0-9]{1,20}))\\s*;?\\s*");
    private static boolean fixedTerminal(String sql){
        var m=TERMINAL.matcher(sql);
        if(!m.matches())return false;
        if(m.group(1)!=null)try{Long.parseUnsignedLong(m.group(1));}catch(NumberFormatException e){return false;}
        return true;
    }
    /** Factual intent only. Never imply that a session, transaction, lock or target exists. */
    public record Control(String family,String target,boolean requestsSnapshot,Evidence.Span span){}
    public static Optional<Control> control(String sql){
        if(!fixedTerminal(sql))return Optional.empty();
        String text=sql.strip().replaceFirst(";$","").stripTrailing();
        String upper=text.toUpperCase(Locale.ROOT).replaceAll("\\s+"," ");
        String kind=switch(upper.split(" ")[0]){
            case "START","BEGIN" -> "BeginTransactionStmt";
            case "COMMIT" -> "CommitStmt";
            case "ROLLBACK" -> "RollbackStmt";
            case "KILL" -> "KillStmt";
            case "UNLOCK" -> "UnlockTablesStmt";
            default -> throw new IllegalArgumentException();
        };
        String target=switch(kind){
            case "KillStmt" -> upper.contains(" QUERY ")?"QUERY":"CONNECTION";
            case "UnlockTablesStmt" -> "TABLE_LOCKS";
            default -> "TRANSACTION";
        };
        int start=sql.indexOf(text);
        return Optional.of(new Control(kind,target,upper.endsWith("CONSISTENT SNAPSHOT"),new Evidence.Span(start,start+text.length())));
    }
    private Item inspect(WorkloadRanking.Row row){
        var c=row.template();
        String excluded=blacklist.skipReason(c);
        if(excluded!=null){
            var skipped=skip(excluded,"按配置跳过此类 SQL；仍计入耗时排名，不生成建议、不访问数据库。");
            return new Item(row.rank(),c.checksum(),c.calls(),c.seconds(),row.meanMs(),row.sharePct(),skipped,List.of(),skipped,skipped);
        }
        List<Observation> hits=new ArrayList<>();
        String sql=c.sample();
        Stage diagnosis,rewrite,verify=skip("OFFLINE_MODE","离线模式未访问数据库；没有执行或测量任何 SQL。");
        // Even a truncated fingerprint can prove the lower bound is over the threshold.
        for(var f:sdk.reviewPerconaFingerprint(c.fingerprint(),limits.get(ReviewLimits.Limit.FINGERPRINT_BYTES)))hits.add(observe(f,"fingerprint"));
        if(sql==null || sql.codePointCount(0,sql.length())>=10000){
            boolean missing=sql==null;
            diagnosis=skip(missing?"NO_SAMPLE":"POSSIBLY_TRUNCATED",missing?"没有代表 SQL；仅可检查已导入指纹。":"代表 SQL 达到固定版导出长度上限，不能当作完整语句审核。");
            rewrite=diagnosis;
        }else{
            String source="example.query";
            // This callback reads raw client text before tokenization. It does not admit SQL.
            for(var f:sdk.reviewClientDelimiter(sql,clientDelimiter))hits.add(observe(f,source));
            try{
                var lexer=CCJSqlParserUtil.newParser(sql);
                String first=lexer.getNextToken().image.toUpperCase(Locale.ROOT);
                boolean client=first.equals("USE") || first.equals("SHOW") && lexer.getToken(1).image.equalsIgnoreCase("DATABASES");
                List<Finding> semantic=first.equals("ALTER") && lexer.getToken(1).image.equalsIgnoreCase("VSCHEMA")?VschemaReview.review(sql):
                        first.equals("STREAM")?StreamProjectionReview.review(sql):client?List.of():Set.of("SELECT","WITH","(").contains(first)?
                        sdk.reviewSql(sql,limits,fixedSoarReview):sdk.reviewMutationSql(sql,policy,limits,fixedSoarReview);
                for(var f:semantic)if(!f.code().equals("CLA.012"))hits.add(observe(f,source));
                diagnosis=new Stage("COMPLETED",hits.isEmpty()?"NO_STATIC_FINDING":"STATIC_FINDINGS",
                        hits.isEmpty()?"本次静态审核未命中；不是性能无问题的证明。":"静态审核已命中；不据此推断实际扫描或耗时。");
            }catch(IllegalArgumentException | net.sf.jsqlparser.parser.TokenMgrException e){
                diagnosis=skip("UNSUPPORTED_SAMPLE_SHAPE","已有语义审核入口不接受此样本形态。");
            }
            // Cross-statement lexical rules do not certify the grammar or authorize execution.
            List<Observation> lexical;
            try{lexical=lexical(sql);}catch(net.sf.jsqlparser.parser.TokenMgrException invalid){lexical=List.of();}
            for(var ob:lexical)if(hits.stream().noneMatch(h->h.code().equals(ob.code())&&h.locations().equals(ob.locations())))hits.add(ob);
            if(diagnosis.status().equals("NOT_ATTEMPTED") && !hits.isEmpty())
                diagnosis=new Stage("PARTIAL","LEXICAL_ONLY","仅有词法或指纹证据，未完成语义审核。");
            if(diagnosis.reasonCode().equals("NO_STATIC_FINDING") && !hits.isEmpty())
                diagnosis=new Stage("COMPLETED","STATIC_FINDINGS","词法审核发现风险；不能从静态证据推断实际耗时。");
            if(fixedTerminal(sql))diagnosis=new Stage("COMPLETED","CONTROL_POLICY_CHECKED",
                    hits.isEmpty()?"已检查此控制语句的指纹策略，未超阈值；没有查询访问路径可评估，未执行语句。":
                    "此控制语句命中已配置的指纹策略；这不是扫描或耗时证据，未执行语句。");
            rewrite=skip("OFFLINE_MODE","本模式只审核，不生成依赖表结构的可执行改写。");
        }
        return new Item(row.rank(),c.checksum(),c.calls(),c.seconds(),row.meanMs(),row.sharePct(),diagnosis,List.copyOf(hits),rewrite,verify);
    }
    private List<Observation> lexical(String sql){
        var findings=new ArrayList<Observation>();
        for(var f:sdk.reviewIdentifierStyle(sql))findings.add(observe(f,"example.query"));
        var lexer=CCJSqlParserUtil.newParser(sql);
        for(var t=lexer.getNextToken();t.kind!=0;t=lexer.getNextToken()){
            String s=t.image; if(s.length()<3)continue;
            char q=s.charAt(0);
            if((q=='\'' || q=='"') && s.charAt(s.length()-1)==q && (s.charAt(1)==' ' || s.charAt(s.length()-2)==' ')){
                int start=t.absoluteBegin-1,end=t.absoluteEnd-1;
                if(start>=0 && end<=sql.length() && s.equals(sql.substring(start,end)))
                    findings.add(new Observation("ARG.009","引号内首尾含空格；核对字面量与 SQL 模式，不自动去除。",
                            List.of(new Location("example.query",new Evidence.Span(start,end),"fragment"))));
            }
        }
        return findings;
    }
    private static Observation observe(Finding f,String source){
        boolean fingerprint=f.code().equals("CLA.012");
        boolean batch=f.code().equals("ARG.012");
        return new Observation(f.code(),fingerprint||batch?f.message()+f.recommendation():f.recommendation(),f.evidence().stream()
                .map(e->(fingerprint || batch && e.metric().equals("input_row_count")) && e.value() instanceof Number n?new Location(source,e.span(),e.metric(),n,e.unit()):new Location(source,e.span(),e.metric())).toList());
    }
}
