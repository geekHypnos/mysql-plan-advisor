package advisor.core;

import java.sql.Connection;
import java.util.*;
import java.util.regex.Pattern;
import net.sf.jsqlparser.statement.alter.Alter;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** Project column types in memory; the only SQL sent to MySQL is SHOW CREATE TABLE. */
final class AlterLobReview {
    private static final String ID="(?:[a-z_][a-z0-9_]*|`[a-z_][a-z0-9_]*`)";
    private static final Pattern HEADER=Pattern.compile("(?is)\\s*ALTER\\s+TABLE\\s+("+ID+"(?:\\."+ID+")?)\\s+([^;]+?)\\s*;?\\s*");
    private static final Pattern DEFINITION=Pattern.compile("(?i)(ADD|MODIFY)\\s+(?:COLUMN\\s+)?("+ID+")\\s+((?:(?:TINY|MEDIUM|LONG)?(?:BLOB|TEXT))|(?:TINY|SMALL|MEDIUM|BIG)?INT|DATE|DATETIME|TIMESTAMP|VARCHAR\\([1-9][0-9]{0,4}\\))(?:\\s+(?:NOT\\s+)?NULL)?");
    private static final Pattern DROP=Pattern.compile("(?i)DROP\\s+COLUMN\\s+("+ID+")");
    private record Change(String action,String column,boolean lob){}

    static List<Finding> inspect(Connection c,String sql,int maxLobs){return prepare(sql,maxLobs,false).inspect(c);}
    static MysqlAdvisor.PreparedMetadataAudit prepare(String sql,int maxLobs,boolean localOnly){
        var header=HEADER.matcher(sql==null?"":sql);
        if(!header.matches() || !(OfflineInput.single(sql) instanceof Alter alter))throw unsupported();
        var changes=new ArrayList<Change>();
        var touched=new HashSet<String>();
        for(var clause:header.group(2).split(",",-1)){
            var definition=DEFINITION.matcher(clause.strip());
            var drop=DROP.matcher(clause.strip());
            Change change;
            if(definition.matches())change=new Change(definition.group(1).toUpperCase(Locale.ROOT),
                    key(definition.group(2)),MutationReview.isLob(definition.group(3)));
            else if(drop.matches())change=new Change("DROP",key(drop.group(1)),false);
            else throw unsupported();
            if(!touched.add(change.column()))throw unsupported();
            changes.add(change);
        }
        if(alter.getAlterExpressions().size()!=changes.size())throw unsupported();
        String[] table=header.group(1).replace("`","").split("\\.");
        if(localOnly && table.length!=1)throw unsupported();
        var location=new Evidence.Span(header.start(1),header.end(1));
        return c->project(c,table,changes,location,maxLobs);
    }
    private static List<Finding> project(Connection c,String[] table,List<Change> changes,Evidence.Span location,int maxLobs){
        var ddl=MetadataReader.persistentDefinition(c,table).orElseThrow(AlterLobReview::unavailable);
        if(ddl.contains("/*!") || !(OfflineInput.mutation(ddl) instanceof CreateTable def)
                || SelectGuard.list(def.getColumnDefinitions()).isEmpty())throw unavailable();
        var columns=new HashMap<String,Boolean>();
        for(var col:def.getColumnDefinitions()){
            if(col.getColDataType()==null || col.getColDataType().getDataType()==null)throw unavailable();
            if(columns.put(key(col.getColumnName()),MutationReview.isLob(col.getColDataType().getDataType()))!=null)throw unavailable();
        }
        for(var change:changes){
            boolean present=columns.containsKey(change.column());
            if(present==change.action().equals("ADD"))
                throw new IllegalArgumentException("列变更与当前表定义冲突："+change.column());
            if(change.action().equals("DROP"))columns.remove(change.column());
            else columns.put(change.column(),change.lob());
        }
        if(columns.isEmpty())throw unsupported();
        int count=Collections.frequency(columns.values(),true);
        if(count<=maxLobs)return List.of();
        return List.of(new Finding("COL.007",Finding.Severity.WARNING,"按当前定义推算，变更后有 "+count+" 个 TEXT/BLOB 列。",
                List.of(Evidence.sql(location,"projectedLobColumns",count,"columns")),"检查常用投影与实际读取量；未执行 ALTER 或验证其可执行性。"));
    }
    private static String key(String raw){
        if(raw.startsWith("`") && raw.endsWith("`"))raw=raw.substring(1,raw.length()-1).replace("``","`");
        return raw.toLowerCase(Locale.ROOT);
    }
    private static IllegalArgumentException unavailable(){return new IllegalArgumentException("无法取得可审查的当前会话持久表定义。");}
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("只支持由简单 ADD/MODIFY 列或 DROP COLUMN 组成的单表 ALTER。");}
}
