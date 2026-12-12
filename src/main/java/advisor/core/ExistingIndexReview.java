package advisor.core;

import java.sql.*;
import java.util.*;
import static advisor.core.ExistingIndexReport.*;

final class ExistingIndexReview {
    static String previewAdd(Connection c,IndexCandidate candidate,String preferred)throws SQLException{
        // Validate the entire detached candidate before any metadata request.
        candidate.previewAddIndex(preferred);
        return candidate.previewAddIndex(allocate(preferred,occupied(c,candidate)));
    }
    static List<String> previewNames(Connection c,List<IndexCandidate> candidates,String prefix)throws SQLException{
        if(candidates.isEmpty())return List.of();
        var first=candidates.getFirst();var preferred=new ArrayList<String>();
        for(var k:candidates){
            if(!first.table().equals(k.table()))throw new IllegalArgumentException("批次必须是同一张表。");
            String name=k.suggestedName(prefix);k.previewAddIndex(name);preferred.add(name);
        }
        var taken=occupied(c,first);
        return preferred.stream().map(name->allocate(name,taken)).toList();
    }
    private static Set<String> occupied(Connection c,IndexCandidate candidate)throws SQLException{
        String[] target=candidate.table().split("\\.",-1);
        if(target.length!=2)throw new IllegalArgumentException("核对名称需要带 schema 的目标表。");
        if(MetadataReader.checkedCatalogDefinition(c,target).isEmpty())
            throw new IllegalArgumentException("无法确认当前会话的持久基础表，不生成命名预览。");
        var occupied=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        try(var stmt=c.createStatement();var rows=stmt.executeQuery("SHOW INDEX FROM "+MetadataReader.quoteNames(target))){
            while(rows.next()){
                String key=rows.getString("Key_name");
                if(key==null || key.isBlank())throw new IllegalArgumentException("索引名元数据不完整。");
                // Functional, invisible and non-BTREE keys still occupy names.
                occupied.add(key);
            }
        }
        return occupied;
    }
    private static String allocate(String preferred,Set<String> occupied){
        if(occupied.add(preferred))return preferred;
        for(int n=2;;n++){
            String suffix="_"+n;
            String name=preferred.substring(0,Math.min(preferred.length(),64-suffix.length()))+suffix;
            if(occupied.add(name))return name;
        }
    }
    static String previewDropCovered(Connection c,String table,String oldName,String retainedName,boolean dependenciesReviewed){
        if(!dependenciesReviewed)throw new IllegalArgumentException("须先复核外键、索引提示、工作负载和 DDL 影响。");
        if(table==null || !table.matches("[A-Za-z_][A-Za-z_0-9]{0,63}\\.[A-Za-z_][A-Za-z_0-9]{0,63}") ||
                oldName==null || retainedName==null || !oldName.matches("[A-Za-z_][A-Za-z_0-9]{0,63}") ||
                !retainedName.matches("[A-Za-z_][A-Za-z_0-9]{0,63}") || oldName.equalsIgnoreCase(retainedName) ||
                oldName.equalsIgnoreCase("PRIMARY"))throw new IllegalArgumentException("须指定带 schema 的表和两个不同的索引。");
        var names=table.split("\\.");
        var report=inspectNames(c,names);
        // Only the ordinary-key side may be removed. Never substitute a proposed ADD for an installed key.
        boolean covered=report.status()==Status.COMPLETE && report.overlaps().stream().anyMatch(o->o.kind()==Kind.LEFT_PREFIX &&
                o.shorter().equals(oldName) && o.other().equals(retainedName));
        if(!covered)throw new IllegalArgumentException("未确认普通索引为指定已存在可见索引的严格左前缀。");
        return "ALTER TABLE "+MetadataReader.quoteNames(names)+" DROP INDEX "+MetadataReader.quoteNames(oldName);
    }
    private static final class Key {
        final String name;
        final TreeMap<Integer,Part> parts=new TreeMap<>();
        String uniqueness;
        boolean usable=true;
        Key(String name){this.name=name;}
        void row(ResultSet r)throws SQLException{
            String col=r.getString("Column_name"), direction=r.getString("Collation"), unique=r.getString("Non_unique");
            String prefix=r.getString("Sub_part");
            if(!"BTREE".equalsIgnoreCase(r.getString("Index_type")) || !"YES".equalsIgnoreCase(r.getString("Visible"))
                || col==null || col.isEmpty() ||
                !("A".equals(direction)||"D".equals(direction)) || !("0".equals(unique)||"1".equals(unique))
                || uniqueness!=null && !uniqueness.equals(unique))usable=false;
            uniqueness=unique;
            try{
                int seq=Integer.parseInt(r.getString("Seq_in_index"));
                Integer n=prefix==null?null:Integer.valueOf(prefix);
                if(seq<1 || n!=null && n<=0 || parts.put(seq,new Part(col,direction,n))!=null)usable=false;
            }catch(NumberFormatException ex){usable=false;}
        }
        boolean complete(){return usable&&!parts.isEmpty()&&parts.lastKey()==parts.size();}
        boolean ordinary(){return "1".equals(uniqueness)&&!"PRIMARY".equalsIgnoreCase(name);}
    }
    static ExistingIndexReport inspect(Connection c,String table){
        if(table==null || !table.matches("[A-Za-z_][A-Za-z_0-9]*(?:\\.[A-Za-z_][A-Za-z_0-9]*)?"))
            throw new IllegalArgumentException("Expected plain table or schema.table");
        return inspectNames(c,table.split("\\."));
    }
    static ExistingIndexReport inspectNames(Connection c,String... names){
        try{return inspectPageTable(c,names);}
        catch(SQLException sessionFailure){return readFailed(String.join(".",names));}
    }
    private static ExistingIndexReport readFailed(String table){
        return new ExistingIndexReport(table,List.of(),List.of("无法完整读取索引字典；不使用部分结果。"),List.of(),Status.INDEX_READ_FAILED);
    }
    static ExistingIndexReport inspectPageTable(Connection c,String... names)throws SQLException{
        var table=String.join(".",names);
        Optional<String> definition;
        try{definition=MetadataReader.checkedCatalogDefinition(c,names);}
        catch(SQLException unavailable){
            TraditionalPlan.Capture.rethrowSessionFailure(unavailable);
            return readFailed(table);
        }
        if(definition.isEmpty())
            return new ExistingIndexReport(table,List.of(),List.of("未确认当前会话的持久基础表，不分析索引。"),List.of(),Status.PERSISTENT_TABLE_UNCONFIRMED);
        var keys=new TreeMap<String,Key>();
        var warnings=new ArrayList<String>();
        try(var s=c.createStatement();var rows=s.executeQuery("SHOW INDEX FROM "+MetadataReader.quoteNames(names))){
            while(rows.next()){
                String name=rows.getString("Key_name");
                if(name==null || name.isEmpty())throw new SQLException("Missing index name");
                keys.computeIfAbsent(name,Key::new).row(rows);
            }
        }catch(SQLException ex){
            TraditionalPlan.Capture.rethrowSessionFailure(ex);
            return readFailed(table);
        }
        if(keys.isEmpty())warnings.add("当前账号未看到索引；不能据此证明表上没有索引。");
        for(var k:keys.values())if(!k.complete())warnings.add(k.name+"：不支持或不完整的索引定义，已跳过。");
        var overlaps=new ArrayList<Overlap>();
        var constraints=new ArrayList<Overlap>();
        var parts=new HashMap<Key,List<Part>>();
        for(var k:keys.values())if(k.complete())parts.put(k,List.copyOf(k.parts.values()));
        for(var k:keys.values()){
            if(!parts.containsKey(k))continue;
            for(var other:keys.values()){
                if(other==k || !parts.containsKey(other))continue;
                var left=parts.get(k);var right=parts.get(other);
                Kind kind=overlap(left,right);
                if(kind==null)continue;
                // Exact pairs are symmetric. Prefer the ordinary key as the shorter side,
                // otherwise choose a stable name order. Constraints never appear in overlaps.
                if(kind==Kind.EXACT && (k.ordinary()==other.ordinary()?k.name.compareTo(other.name)>0:!k.ordinary()))continue;
                (k.ordinary()?overlaps:constraints).add(new Overlap(k.name,other.name,kind,left,right));
            }
        }
        var ordinary=new TreeMap<String,List<Part>>();
        parts.forEach((k,p)->{if(k.ordinary())ordinary.put(k.name,p);});
        return new ExistingIndexReport(table,overlaps,warnings,constraints,warnings.isEmpty()?Status.COMPLETE:Status.PARTIAL,ordinary);
    }
    private static Kind overlap(List<Part> left,List<Part> right){
        if(left.size()>right.size())return null;
        for(int i=0;i<left.size();i++){
            var a=left.get(i);var b=right.get(i);
            if(!a.column().equals(b.column()) || !a.direction().equals(b.direction()))return null;
            if(Objects.equals(a.prefixLength(),b.prefixLength()))continue;
            // (a(4),b) and (a(8),b) do not order b the same way. Only the last
            // matched part may be shorter, and this is not an exact key definition.
            return i==left.size()-1 && a.prefixLength()!=null &&
                    (b.prefixLength()==null || a.prefixLength()<b.prefixLength())?Kind.PART_PREFIX:null;
        }
        return left.size()==right.size()?Kind.EXACT:Kind.LEFT_PREFIX;
    }
}
