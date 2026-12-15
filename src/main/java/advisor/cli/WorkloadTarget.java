package advisor.cli;

import advisor.core.MysqlAdvisor;
import advisor.core.AutomaticShape;
import advisor.core.UnboundParameterException;
import advisor.workload.PtDigestReader.Template;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.JsonFactory;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Operator-owned mapping, not an endpoint or command supplied by a digest. Each checksum
 * is attested against the independently confirmed complete example text and source schema. */
record WorkloadTarget(String url,String user,String sourceSchema,Map<String,Attestation> samples) {
    enum DoubleQuotes { STRING_LITERAL, IDENTIFIER }
    record Attestation(String schema,String sha256,DoubleQuotes doubleQuotes,String secondSha256){
        Attestation(String schema,String sha256,DoubleQuotes mode){this(schema,sha256,mode,null);}
        Attestation(String schema,String sha256){this(schema,sha256,null);}
    }
    record Rejection(String code,String message,String detailCode){
        Rejection(String code,String message){this(code,message,null);}
    }
    record Admission(MysqlAdvisor.PreparedAnalysis prepared,MysqlAdvisor.PreparedMetadataAudit metadata,MysqlAdvisor.PreparedIndexRead indexes,Rejection rejection,MysqlAdvisor.PreparedLocalSteps metadataRewrite,boolean queryIndexOnly){
        boolean rewriteMetadataOnly(){return metadataRewrite!=null;}
        Admission(MysqlAdvisor.PreparedAnalysis p,MysqlAdvisor.PreparedMetadataAudit m,MysqlAdvisor.PreparedIndexRead i,Rejection r){this(p,m,i,r,null,false);}
    }
    WorkloadTarget {
        if(url==null || !url.matches("jdbc:mysql://(?:[a-zA-Z0-9.-]+|\\[[0-9a-fA-F:]+\\])(?::[0-9]{1,5})?/[a-zA-Z0-9_]+")
                || user==null || !user.matches("[a-zA-Z0-9_.$-]+") || sourceSchema==null || !sourceSchema.matches("[a-zA-Z0-9_]+"))
            throw new IllegalArgumentException("目标配置无效");
        samples=Map.copyOf(samples);
        for(var e:samples.entrySet())if(!e.getKey().matches("[0-9A-F]{1,64}") || e.getValue().sha256()==null
                || !e.getValue().sha256().matches("[a-f0-9]{64}") || e.getValue().schema()==null
                || e.getValue().secondSha256()!=null && !e.getValue().secondSha256().matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("无效的完整样本证明");
    }
    static WorkloadTarget read(Path path)throws IOException{
        WorkloadTarget target;try(var parser=strict(path)){target=parser.readValueAs(WorkloadTarget.class);}
        if(target==null)throw new IOException("目标配置无效");
        return target;
    }
    static com.fasterxml.jackson.core.JsonParser strict(Path path)throws IOException{
        byte[] bytes;try(var in=Files.newInputStream(path)){bytes=in.readNBytes(1024*1024+1);}
        if(bytes.length>1024*1024)throw new IOException("目标配置过大");
        return new ObjectMapper(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS).createParser(bytes);
    }
    static String sha(String sql){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    private static Admission denied(String code,String message){return new Admission(null,null,null,new Rejection(code,message));}
    Admission admit(Template t){return admit(t,false);}
    Admission admit(Template t,boolean allowMetadata){return admit(t,allowMetadata,false,WorkloadSettings.DEFAULT);}
    Admission admit(Template t,boolean allowMetadata,boolean writeIndexes,WorkloadSettings settings){
        return admit(t,allowMetadata,writeIndexes,settings,null,false);
    }
    Admission admit(Template t,boolean allowMetadata,boolean writeIndexes,WorkloadSettings settings,WorkloadRewrites rewrites){
        return admit(t,allowMetadata,writeIndexes,settings,rewrites,false);
    }
    Admission admit(Template t,boolean allowMetadata,boolean writeIndexes,WorkloadSettings settings,WorkloadRewrites rewrites,boolean fixedPolicy){
        return admit(t,allowMetadata,writeIndexes,settings,rewrites,fixedPolicy,AutomaticShape.Kind.rows);
    }
    Admission admit(Template t,boolean allowMetadata,boolean writeIndexes,WorkloadSettings settings,WorkloadRewrites rewrites,boolean fixedPolicy,AutomaticShape.Kind family){
        return admitSample(t.checksum(),t.sample(),false,allowMetadata,writeIndexes,settings,rewrites,fixedPolicy,family);
    }
    Admission admitSample(String checksum,String sql,boolean second,boolean allowMetadata,boolean writeIndexes,
                          WorkloadSettings settings,WorkloadRewrites rewrites,boolean fixedPolicy,AutomaticShape.Kind family){
        if(sql!=null && !StandardCharsets.UTF_8.newEncoder().canEncode(sql))return denied("SAMPLE_NOT_CONFIRMED","无效 UTF-8");
        if(sql==null)return denied("NO_SAMPLE","没有完整代表 SQL。");
        if(sql.codePointCount(0,sql.length())>=10000)return denied("POSSIBLY_TRUNCATED","代表 SQL 达到固定版导出上限。");
        String first;
        try{
            var parser=net.sf.jsqlparser.parser.CCJSqlParserUtil.newParser(sql);
            first=parser.getToken(1).image.toUpperCase(Locale.ROOT);
            for(var token=parser.getNextToken();token.kind!=0;token=parser.getNextToken()){
                if(token.image.equals("?"))return denied("UNBOUND_PARAMETER","不能在线分析未绑定参数；请提供独立核实的具体样本。");
                if(token.image.equals(";") && parser.getToken(1).kind!=0)return denied("MULTIPLE_STATEMENTS","单个样本包含多条语句；不拆分或执行。");
            }
        }
        catch(net.sf.jsqlparser.parser.TokenMgrException invalid){return denied("UNSUPPORTED_ONLINE_SHAPE","无法读取单条 SQL 的起始标记。");}
        boolean indexOnly=allowMetadata && writeIndexes && Set.of("INSERT","REPLACE","UPDATE","DELETE").contains(first);
        boolean writeRewrite=allowMetadata && rewrites!=null && rewrites.writeProjectionOnly() && Set.of("INSERT","REPLACE").contains(first);
        if(!indexOnly && !writeRewrite && !Set.of("SELECT","WITH","(").contains(first) && !(allowMetadata && Set.of("UPDATE","ALTER","CREATE").contains(first)))
            return denied("OFFLINE_AUDIT_ONLY","已保留原排名和离线审核；该语句不进入此模式的在线路径，也不执行报告附带的替代查询。");
        var confirmed=samples.get(checksum);
        if(confirmed==null || !sha(sql).equals(second?confirmed.secondSha256():confirmed.sha256()))return denied("SAMPLE_NOT_CONFIRMED","请用独立来源确认该模板的完整代表 SQL，不要从这份聚合报告反推签名。");
        if(!sourceSchema.equals(confirmed.schema()))return denied("SCHEMA_AMBIGUOUS","独立样本的来源库与目标映射不符。");
        try{
            var sdk=new MysqlAdvisor();
            if(writeRewrite){
                var local=rewrites.prepareLocalMetadata(sql,true);
                if(local!=null)return localAdmission(local,sdk,sql,settings,writeIndexes,false);
                if(!indexOnly)return denied("UNSUPPORTED_ONLINE_SHAPE","不支持该写语句的本库列清单预览；不执行写入。");
            }
            if(indexOnly){
                var indices=sdk.prepareWorkloadWriteIndexes(sql,settings.index());
                MysqlAdvisor.PreparedMetadataAudit metadata=null;
                // Some indexable write forms have no corresponding primary-key assignment audit.
                if(first.equals("UPDATE"))try{metadata=sdk.prepareWorkloadMetadata(sql,settings.limits(),fixedPolicy);}catch(IllegalArgumentException notApplicable){/* independent index route */}
                return new Admission(null,metadata,indices,null);
            }
            if(allowMetadata && writeIndexes && (first.equals("ALTER")||first.equals("CREATE"))){
                var check=sdk.prepareIndexNameAudit(sql);
                if(check!=null)return new Admission(null,check,null,null);
            }
            if(allowMetadata){
                var metadata=sdk.prepareWorkloadMetadata(sql,settings.limits(),fixedPolicy);
                if(metadata!=null)return new Admission(null,metadata,null,null);
            }
            String exactDatabase=sourceSchema.equals(url.substring(url.lastIndexOf('/')+1))?sourceSchema:null;
            MysqlAdvisor.PreparedAnalysis q;
            try{q=sdk.prepareAutomatic(sql,settings.index(),family);}
            catch(IllegalArgumentException outside){
                if(allowMetadata && rewrites!=null && first.equals("SELECT")){
                    var local=rewrites.prepareLocalMetadata(sql,false);
                    if(local!=null)return localAdmission(local,sdk,sql,settings,writeIndexes,true);
                }
                if(allowMetadata && writeIndexes && (first.equals("SELECT") || first.equals("("))){
                    var indexes=sdk.prepareWorkloadQueryIndexes(sql,settings.index(),exactDatabase,confirmed.doubleQuotes()==DoubleQuotes.STRING_LITERAL);
                    return new Admission(null,null,indexes,null,null,true);
                }
                if(allowMetadata && fixedPolicy && first.equals("SELECT"))
                    return new Admission(null,sdk.prepareLocalComparisons(sql),null,null);
                throw outside;
            }
            if(q.hasQualifiedTable()){
                if(allowMetadata && writeIndexes && exactDatabase!=null){
                    var indexes=sdk.prepareWorkloadQueryIndexes(sql,settings.index(),exactDatabase,confirmed.doubleQuotes()==DoubleQuotes.STRING_LITERAL);
                    return new Admission(null,null,indexes,null,null,true);
                }
                return denied("SCHEMA_AMBIGUOUS","不将显式限定的来源库名重定向到副本。");
            }
            return new Admission(q,null,null,null);
        }catch(MysqlAdvisor.DoubleQuoteModeRequired ambiguous){
            return confirmed.doubleQuotes()==DoubleQuotes.IDENTIFIER
                    ?denied("QUOTED_IDENTIFIER_NOT_SUPPORTED","来源会话将双引号解释为标识符；此索引审核入口不绑定该形式。")
                    :denied("SOURCE_QUOTE_MODE_NOT_CONFIRMED","不能从 SQL 猜测双引号的含义；请在独立样本证明中确认来源会话的模式。");
        }catch(advisor.core.InvalidCountGrouping invalid){return denied(invalid.code(),invalid.getMessage());}
        catch(AutomaticShape.Invalid e){
            return new Admission(null,null,null,new Rejection("SOURCE_OUTSIDE_COMPARE_SHAPE",e.getMessage(),e.detailCode()));
        }
        catch(UnboundParameterException e){return denied("UNBOUND_PARAMETER",e.getMessage());}
        catch(IllegalArgumentException | net.sf.jsqlparser.parser.TokenMgrException e){return denied("UNSUPPORTED_ONLINE_SHAPE","不是允许在线分析的单条只读查询；保留离线审核结果。");}
    }
    private static Admission localAdmission(MysqlAdvisor.PreparedLocalSteps local,MysqlAdvisor sdk,String sql,
            WorkloadSettings settings,boolean withIndexes,boolean select){
        MysqlAdvisor.PreparedIndexRead indexes=null;
        if(withIndexes)try{
            indexes=select?sdk.prepareWorkloadQueryIndexes(sql,settings.index()):sdk.prepareWorkloadWriteIndexes(sql,settings.index());
        }catch(IllegalArgumentException outsideIndexShape){
            // The local rewrite already independently admitted every source, never execute the sample.
        }
        return new Admission(null,null,indexes,null,local,select && indexes!=null);
    }
    Rejection reject(Template t){return admit(t).rejection();}
}
