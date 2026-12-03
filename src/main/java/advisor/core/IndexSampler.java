package advisor.core;

import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;

/** SELECT-only aggregate probes for a separate, stable fixture; no application SQL or values in the probe. */
final class IndexSampler {
    private static final int MAX_TABLES=4, MAX_ROWS=4096, MAX_COLUMNS=8;
    private static final long PAYLOAD_PER_TABLE=2L*1024*1024;
    static SampledIndexes review(VerificationConnectionFactory factory,List<ParsedQuery> branches,Set<String> tables,
                                 AnalyzeOptions options,int limit,double threshold)throws SQLException{
        if(limit<1 || limit>MAX_ROWS || !Double.isFinite(threshold) || threshold<0 || threshold>100 ||
                tables.size()>MAX_TABLES)throw new IllegalArgumentException("invalid index sampling limits");
        if(options.maxIndexColumns()==0)return new SampledIndexes(List.of(),List.of(),List.of(),List.of("maxIndexColumns=0：不采样或生成索引候选。"));
        if(tables.isEmpty())return new SampledIndexes(List.of(),List.of(),List.of(),List.of());
        try(var connection=factory.open()){
            var meta=MetadataReader.forSampling(connection,tables);
            var advisor=IndexAdvisor.prepare(ColumnResolver.resolve(branches,meta.columns()),meta);
            var warnings=new ArrayList<>(meta.warnings());
            var counts=new ArrayList<SampledIndexes.Count>();
            var unique=new ArrayList<SampledIndexes.UniqueColumn>();
            var scores=new HashMap<String,Map<String,Double>>();
            for(var entry:advisor.filterColumns().entrySet()){
                var table=entry.getKey();
                var keys=meta.samplingKeys().get(table);
                if(keys==null){
                    warnings.add(table+"：无法确认为本地 InnoDB 基础表，未读取表数据。");continue;
                }
                var cols=new ArrayList<String>();
                var tableScores=new HashMap<String,Double>();
                scores.put(table,tableScores);
                long remaining=PAYLOAD_PER_TABLE/(limit+1);
                for(var col:entry.getValue()){
                    if(keys.contains(col)){
                        unique.add(new SampledIndexes.UniqueColumn(table,col));tableScores.put(col,100d);continue;
                    }
                    String type=meta.types().get(table).get(col);
                    if(type.endsWith("text") || type.endsWith("blob")){
                        warnings.add(table+"."+col+"：不物化大对象；前缀选择性未评估。");continue;
                    }
                    long bytes=meta.widths().getOrDefault(table,Map.of()).getOrDefault(col,IndexWidth.UNKNOWN).sampleBytes();
                    if(bytes<=0 || bytes>remaining || cols.size()==MAX_COLUMNS || !identifier(col)){
                        warnings.add(table+"."+col+"：未采样（宽度、标识符或采样预算限制）。");continue;
                    }
                    cols.add(col);remaining-=bytes;
                }
                if(cols.isEmpty())continue;
                var measured=probe(connection,table,cols,limit,warnings);
                counts.addAll(measured.values());
                measured.forEach((col,count)->tableScores.put(col,count.percent()));
                for(var count:measured.values())if(count.percent()<threshold)
                    warnings.add(table+"."+count.column()+"：隔离样本非 NULL 不同值占比 "+count.percent()+"% 低于显式阈值 "+threshold+"%。");
            }
            return new SampledIndexes(advisor.candidates(options,scores,threshold),counts,unique,warnings);
        }
    }
    private static boolean identifier(String name){return name.matches("[A-Za-z_][A-Za-z_0-9]*");}
    private static String quote(String name){
        if(!identifier(name))throw new IllegalArgumentException("unexpected metadata identifier");
        return "`"+name+"`";
    }
    private static Map<String,SampledIndexes.Count> probe(Connection c,String table,List<String> cols,int limit,
                                                           List<String> warnings)throws SQLException{
        var quoted=cols.stream().map(IndexSampler::quote).toList();
        var name=Arrays.stream(table.split("\\.",-1)).map(IndexSampler::quote).collect(Collectors.joining("."));
        var aggregates=quoted.stream().map(col->"COUNT(DISTINCT "+col+")").collect(Collectors.joining(", "));
        String sql="SELECT /*+ MAX_EXECUTION_TIME(1000) */ COUNT(*), "+aggregates+" FROM (SELECT "+
                String.join(", ",quoted)+" FROM "+name+" LIMIT "+(limit+1)+") AS sample_rows";
        try(var st=c.createStatement()){
            st.setQueryTimeout(2);
            try(var rs=st.executeQuery(sql)){
                if(!rs.next())throw new IllegalArgumentException("missing count");
                int rows=Integer.parseInt(rs.getString(1));
                if(rows==0 || rows>limit){
                    warnings.add(table+(rows==0?"：空表，未评估选择性。":"：超过行数上限，不将截断的行外推到整表。"));
                    return Map.of();
                }
                var result=new LinkedHashMap<String,SampledIndexes.Count>();
                for(int i=0;i<cols.size();i++){
                    var col=cols.get(i);
                    result.put(col,new SampledIndexes.Count(table,col,Integer.parseInt(rs.getString(2+i)),rows));
                }
                return result;
            }
        }catch(IllegalArgumentException badCount){
            warnings.add(table+"：采样计数无效，未用于排序。");return Map.of();
        }catch(SQLException e){
            // Do not continue issuing reads after a timeout, cancellation or broken connection.
            if(e.getErrorCode()!=1142 && e.getErrorCode()!=1143)throw e;
            warnings.add(table+"：无采样读取权限，保留未采样的建议。");return Map.of();
        }
    }
}
