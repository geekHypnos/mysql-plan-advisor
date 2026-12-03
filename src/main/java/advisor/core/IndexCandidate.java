package advisor.core;
import java.util.*;

public record IndexCandidate(String table,List<String> columns,String reason,String validation,Map<String,Integer> prefixLengths){
    public IndexCandidate(String table,List<String> columns,String reason,String validation){this(table,columns,reason,validation,Map.of());}
    public String displayColumns(){return String.join(", ",columns.stream().map(c->prefixLengths.containsKey(c)?c+"("+prefixLengths.get(c)+")":c).toList());}
    /** SOAR-style preferred name; the result is not a catalog reservation. */
    public String suggestedName(){return suggestedName("idx_");}
    public String suggestedName(String prefix){return suggestedName(prefix,columns);}
    static String suggestedName(String prefix,List<String> columns){
        if(prefix==null || !prefix.matches("(?:[A-Za-z_][A-Za-z_0-9]{0,63})?") || columns.isEmpty())
            throw new IllegalArgumentException("索引名前缀无效或缺少索引列。");
        // Check every part, even those beyond the naming cutoff. Accepted names are ASCII.
        for(String column:columns)previewName(column);
        String name=prefix+String.join("_",columns);
        if(name.length()>64)name=name.substring(0,64).replaceFirst("_+$","");
        if(name.isEmpty() || "PRIMARY".equalsIgnoreCase(name))
            throw new IllegalArgumentException("派生的普通索引名为空或保留名，请显式指定名称。");
        return name;
    }
    /** Explicit, detached preview. Never checks name availability, executes DDL or drops a key. */
    public String previewAddIndex(String indexName){
        var parts=table==null?new String[0]:table.split("\\.",-1);
        if(parts.length<1 || parts.length>2 || columns.isEmpty() || columns.size()>16 ||
                "PRIMARY".equalsIgnoreCase(indexName) || !columns.containsAll(prefixLengths.keySet()))
            throw new IllegalArgumentException("无法表示该普通索引候选。");
        var target=new StringJoiner(".");for(String part:parts)target.add(previewName(part));
        var seen=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var keys=new StringJoiner(", ");
        for(String col:columns){
            var quoted=previewName(col);Integer length=prefixLengths.get(col);
            if(!seen.add(col) || length!=null && length<=0)throw new IllegalArgumentException("索引列重复或前缀长度无效。");
            keys.add(length==null?quoted:quoted+"("+length+")");
        }
        return "ALTER TABLE "+target+" ADD INDEX "+previewName(indexName)+" ("+keys+")";
    }
    private static String previewName(String id){
        if(id==null || id.length()>64)throw new IllegalArgumentException("标识符无效。");
        return VisibleColumns.quote(id);
    }
    public IndexCandidate {columns=List.copyOf(columns);prefixLengths=Map.copyOf(prefixLengths);}
}
