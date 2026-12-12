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
    // Shared, bounded type grammar; placeholders, expressions and extra statements never enter JDBC.
    private static final String TYPE_SUFFIX="\\s+((?:(?:TINY|MEDIUM|LONG)?(?:BLOB|TEXT))|(?:TINY|SMALL|MEDIUM|BIG)?INT|DATE|DATETIME|TIMESTAMP|VARCHAR\\([1-9][0-9]{0,4}\\)|DECIMAL\\(\\s*[1-9][0-9]?\\s*,\\s*[0-9]{1,2}\\s*\\))(?:\\s+(?:NOT\\s+)?NULL)?";
    private static final String POSITION="(?:\\s+(?:FIRST|AFTER\\s+("+ID+")))?";
    private static final Pattern DEFINITION=Pattern.compile("(?i)(ADD|MODIFY)\\s+(?:COLUMN\\s+)?("+ID+")"+TYPE_SUFFIX+POSITION);
    private static final Pattern ADD_LIST=Pattern.compile("(?is)ADD\\s+(?:COLUMN\\s+)?\\((.+)\\)");
    private static final Pattern MEMBER=Pattern.compile("(?i)("+ID+")"+TYPE_SUFFIX);
    private static final Pattern DECIMAL=Pattern.compile("(?i)DECIMAL\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\)");
    private static final Pattern CHANGE=Pattern.compile("(?i)CHANGE\\s+(?:COLUMN\\s+)?("+ID+")\\s+("+ID+")"+TYPE_SUFFIX+POSITION);
    private static final Pattern DROP=Pattern.compile("(?i)DROP\\s+COLUMN\\s+("+ID+")");
    private record Change(String action,String column,String destination,boolean lob,String after){}

    static List<Finding> inspect(Connection c,String sql,int maxLobs){return prepare(sql,maxLobs,false).inspect(c);}
    static MysqlAdvisor.PreparedMetadataAudit prepare(String sql,int maxLobs,boolean localOnly){
        var header=HEADER.matcher(sql==null?"":sql);
        if(!header.matches() || !(OfflineInput.single(sql) instanceof Alter alter))throw unsupported();
        var changes=new ArrayList<Change>();
        var touched=new HashSet<String>();
        var clauses=splitClauses(header.group(2));
        if(alter.getAlterExpressions().size()!=clauses.size())throw unsupported();
        for(int i=0;i<clauses.size();i++){
            String clause=clauses.get(i);
            var list=ADD_LIST.matcher(clause.strip());
            if(list.matches()){
                var cols=splitClauses(list.group(1));
                var astCols=SelectGuard.list(alter.getAlterExpressions().get(i).getColDataTypeList());
                if(astCols.size()!=cols.size())throw unsupported();
                for(int j=0;j<cols.size();j++){
                    var m=MEMBER.matcher(cols.get(j).strip());
                    if(!m.matches() || !key(m.group(1)).equals(key(astCols.get(j).getColumnName())))throw unsupported();
                    String name=key(m.group(1));
                    add(new Change("ADD",name,name,lob(m.group(2)),null),changes,touched);
                }
            }else append(clause,changes,touched);
        }
        String[] table=header.group(1).replace("`","").split("\\.");
        if(localOnly && table.length!=1)throw unsupported();
        var location=new Evidence.Span(header.start(1),header.end(1));
        return c->project(c,table,changes,location,maxLobs);
    }
    private static List<String> splitClauses(String sql){
        var parts=new ArrayList<String>();int depth=0,start=0;
        for(int i=0;i<sql.length();i++)switch(sql.charAt(i)){
            case '(' -> depth++;
            case ')' -> {if(--depth<0)throw unsupported();}
            case ',' -> {if(depth==0){parts.add(sql.substring(start,i));start=i+1;}}
        }
        if(depth!=0)throw unsupported();
        parts.add(sql.substring(start));return parts;
    }
    private static boolean lob(String type){
        var match=DECIMAL.matcher(type);
        if(match.matches()){
            int precision=Integer.parseInt(match.group(1)),scale=Integer.parseInt(match.group(2));
            if(precision>65||scale>30||scale>precision)throw unsupported();
        }
        return MutationReview.isLob(type);
    }
    private static void append(String clause,List<Change> changes,Set<String> touched){
        var definition=DEFINITION.matcher(clause.strip());
        var rename=CHANGE.matcher(clause.strip());
        var drop=DROP.matcher(clause.strip());
        Change change;
        if(definition.matches())change=new Change(definition.group(1).toUpperCase(Locale.ROOT),
                key(definition.group(2)),key(definition.group(2)),lob(definition.group(3)),definition.group(4));
        else if(rename.matches())change=new Change("CHANGE",key(rename.group(1)),key(rename.group(2)),lob(rename.group(3)),rename.group(4));
        else if(drop.matches())change=new Change("DROP",key(drop.group(1)),key(drop.group(1)),false,null);
        else throw unsupported();
        add(change,changes,touched);
    }
    private static void add(Change change,List<Change> changes,Set<String> touched){
        if(!touched.add(change.column()) || !change.column().equals(change.destination()) && !touched.add(change.destination()))throw unsupported();
        changes.add(change);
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
            if(!change.destination().equals(change.column()) && columns.containsKey(change.destination()))
                throw new IllegalArgumentException("目标列已存在："+change.destination());
            if(change.after()!=null){
                String after=key(change.after());
                if(!columns.containsKey(after) || after.equals(change.column()) || after.equals(change.destination()))
                    throw new IllegalArgumentException("AFTER 位置无法绑定到另一已知列。");
            }
            columns.remove(change.column());
            if(!change.action().equals("DROP"))columns.put(change.destination(),change.lob());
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
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("只支持由简单 ADD/MODIFY/CHANGE 列或 DROP COLUMN 组成的单表 ALTER。");}
}
