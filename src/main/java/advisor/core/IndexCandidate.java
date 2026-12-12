package advisor.core;
import java.util.*;

public record IndexCandidate(String table,List<String> columns,String reason,String validation,Map<String,Integer> prefixLengths,List<Source> sources){
    /** Zero-based query-local block and the table name/alias visible in it. */
    public record Source(int queryBlock,String alias){}
    public IndexCandidate(String table,List<String> columns,String reason,String validation,Map<String,Integer> prefixLengths){
        this(table,columns,reason,validation,prefixLengths,List.of());
    }
    public IndexCandidate(String table,List<String> columns,String reason,String validation){this(table,columns,reason,validation,Map.of());}
    public String displayColumns(){return String.join(", ",columns.stream().map(c->prefixLengths.containsKey(c)?c+"("+prefixLengths.get(c)+")":c).toList());}
    /** SOAR-style preferred name; the result is not a catalog reservation. */
    public String suggestedName(){return suggestedName("idx_");}
    public String suggestedName(String prefix){return suggestedName(prefix,columns);}
    static String suggestedName(String prefix,List<String> columns){
        if(prefix==null || !prefix.matches("(?:[A-Za-z_][A-Za-z_0-9]{0,63})?") || columns.isEmpty())
            throw new IllegalArgumentException("索引名前缀无效或缺少索引列。");
        // Check every part, even those beyond the naming cutoff. Inputs are raw identifier components, not fragments of SQL.
        for(String column:columns)previewName(column);
        String name=prefix+String.join("_",columns);
        if(name.length()>64)name=name.substring(0,64).replaceFirst("[_ ]+$","");
        if(name.isEmpty() || "PRIMARY".equalsIgnoreCase(name))
            throw new IllegalArgumentException("派生的普通索引名为空或保留名，请显式指定名称。");
        return name;
    }
    /** Explicit, detached preview. Never checks name availability, executes DDL or drops a key. */
    public String previewAddIndex(String indexName){
        return "ALTER TABLE "+quotedTarget()+" "+previewAddClause(indexName);
    }
    private String quotedTarget(){
        var parts=table==null?new String[0]:table.split("\\.",-1);
        if(parts.length<1 || parts.length>2)throw new IllegalArgumentException("目标表无效。");
        var target=new StringJoiner(".");
        for(String part:parts){
            if(part.indexOf('/')>=0 || part.indexOf('\\')>=0)throw new IllegalArgumentException("目标表无效。");
            target.add(previewName(part));
        }
        return target.toString();
    }
    public String previewAddClause(String indexName){
        if(columns.isEmpty() || columns.size()>16 ||
                "PRIMARY".equalsIgnoreCase(indexName) || !columns.containsAll(prefixLengths.keySet()))
            throw new IllegalArgumentException("无法表示该普通索引候选。");
        var seen=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var keys=new StringJoiner(", ");
        for(String col:columns){
            var quoted=previewName(col);Integer length=prefixLengths.get(col);
            if(!seen.add(col) || length!=null && length<=0)throw new IllegalArgumentException("索引列重复或前缀长度无效。");
            keys.add(length==null?quoted:quoted+"("+length+")");
        }
        return "ADD INDEX "+previewName(indexName)+" ("+keys+")";
    }
    private static String previewName(String id){
        if(!MetadataReader.validName(id) || id.endsWith(" ") || id.indexOf('.')>=0 || id.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("标识符无效。");
        return MetadataReader.quoteNames(id);
    }
    public IndexCandidate {columns=List.copyOf(columns);prefixLengths=Map.copyOf(prefixLengths);sources=List.copyOf(sources);}
}
