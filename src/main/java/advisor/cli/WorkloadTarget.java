package advisor.cli;

import advisor.core.MysqlAdvisor;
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
    record Attestation(String schema,String sha256){}
    record Rejection(String code,String message){}
    record Admission(MysqlAdvisor.PreparedAnalysis prepared,MysqlAdvisor.PreparedMetadataAudit metadata,Rejection rejection){}
    WorkloadTarget {
        if(url==null || !url.matches("jdbc:mysql://(?:[a-zA-Z0-9.-]+|\\[[0-9a-fA-F:]+\\])(?::[0-9]{1,5})?/[a-zA-Z0-9_]+")
                || user==null || !user.matches("[a-zA-Z0-9_.$-]+") || sourceSchema==null || !sourceSchema.matches("[a-zA-Z0-9_]+"))
            throw new IllegalArgumentException("目标配置无效");
        samples=Map.copyOf(samples);
        for(var e:samples.entrySet())if(!e.getKey().matches("[0-9A-F]{1,64}") || e.getValue().sha256()==null
                || !e.getValue().sha256().matches("[a-f0-9]{64}") || e.getValue().schema()==null)
            throw new IllegalArgumentException("无效的完整样本证明");
    }
    static WorkloadTarget read(Path path)throws IOException{
        byte[] bytes;try(var in=Files.newInputStream(path)){bytes=in.readNBytes(1024*1024+1);}
        if(bytes.length>1024*1024)throw new IOException("目标配置过大");
        return new ObjectMapper(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(bytes,WorkloadTarget.class);
    }
    static String sha(String sql){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    private static Admission denied(String code,String message){return new Admission(null,null,new Rejection(code,message));}
    Admission admit(Template t){return admit(t,false);}
    Admission admit(Template t,boolean allowMetadata){
        String sql=t.sample();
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
        if(!Set.of("SELECT","WITH","(").contains(first) && !(allowMetadata && Set.of("UPDATE","ALTER","CREATE").contains(first)))
            return denied("OFFLINE_AUDIT_ONLY","已保留原排名和离线审核；该语句不进入此模式的在线路径，也不执行报告附带的替代查询。");
        var confirmed=samples.get(t.checksum());
        if(confirmed==null || !sha(sql).equals(confirmed.sha256()))return denied("SAMPLE_NOT_CONFIRMED","请用独立来源确认该模板的完整代表 SQL，不要从这份聚合报告反推签名。");
        if(!sourceSchema.equals(confirmed.schema()))return denied("SCHEMA_AMBIGUOUS","独立样本的来源库与目标映射不符。");
        try{
            var sdk=new MysqlAdvisor();
            if(allowMetadata){
                var metadata=sdk.prepareWorkloadMetadata(sql);
                if(metadata!=null)return new Admission(null,metadata,null);
            }
            var q=sdk.prepareAnalysis(sql);
            if(q.hasQualifiedTable())return denied("SCHEMA_AMBIGUOUS","不将显式限定的来源库名重定向到副本。");
            return new Admission(q,null,null);
        }catch(UnboundParameterException e){return denied("UNBOUND_PARAMETER",e.getMessage());}
        catch(IllegalArgumentException | net.sf.jsqlparser.parser.TokenMgrException e){return denied("UNSUPPORTED_ONLINE_SHAPE","不是允许在线分析的单条只读查询；保留离线审核结果。");}
    }
    Rejection reject(Template t){return admit(t).rejection();}
}
