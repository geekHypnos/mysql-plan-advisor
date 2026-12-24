package advisor.core;

import java.sql.*;
import java.util.*;
import java.util.regex.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** Conditional index-name projection, not a virtual SQL executor. Never interprets digest order as history. */
public final class IndexNameHistory {
    private IndexNameHistory(){}
    public record Step(int statementIndex,String table,String indexName,String reasonCode,Evidence.Span span){}
    private static final String ID="(?:[A-Za-z_][A-Za-z_0-9]{0,63}|`[A-Za-z_][A-Za-z_0-9]{0,63}`)";
    private static final String PART=ID+"(?:\\s*\\(\\s*[1-9][0-9]{0,4}\\s*\\))?(?:\\s+(?:ASC|DESC))?";
    private static final String PARTS="\\s*\\(\\s*"+PART+"(?:\\s*,\\s*"+PART+"){0,15}\\s*\\)";
    private static final String T="(?<tbl>"+ID+")",K="(?<idx>"+ID+")";
    private static Pattern pattern(String body){return Pattern.compile("(?i)\\s*"+body+"\\s*;?\\s*");}
    enum Op { ADD,DROP,RENAME }
    private record Shape(Op op,Pattern syntax){}
    private static final List<Shape> SHAPES=List.of(
        new Shape(Op.ADD,pattern("CREATE\\s+(?:UNIQUE\\s+)?INDEX\\s+"+K+"\\s+ON\\s+"+T+"(?<parts>"+PARTS+")")),
        new Shape(Op.ADD,pattern("ALTER\\s+TABLE\\s+"+T+"\\s+ADD\\s+(?:UNIQUE\\s+)?(?:KEY|INDEX)\\s+"+K+"(?<parts>"+PARTS+")")),
        new Shape(Op.DROP,pattern("DROP\\s+INDEX\\s+"+K+"\\s+ON\\s+"+T)),
        new Shape(Op.DROP,pattern("ALTER\\s+TABLE\\s+"+T+"\\s+DROP\\s+(?:KEY|INDEX)\\s+"+K)),
        new Shape(Op.RENAME,pattern("ALTER\\s+TABLE\\s+"+T+"\\s+RENAME\\s+(?:KEY|INDEX)\\s+(?<old>"+ID+")\\s+TO\\s+"+K)));
    private static final Pattern CREATE=Pattern.compile("(?i)\\s*CREATE\\s+TABLE\\s+"+T+"\\s*\\(");
    private static final Pattern TABLE_RENAME=pattern("ALTER\\s+TABLE\\s+"+T+"\\s+RENAME\\s+(?:(?:TO|AS)\\s+)?(?<dest>"+ID+")");
    private static final Pattern STANDALONE_RENAME=pattern("RENAME\\s+TABLE\\s+"+T+"\\s+TO\\s+(?<dest>"+ID+")");
    private static final Pattern DROP_TABLE=pattern("DROP\\s+TABLE\\s+"+T);
    static String droppedTable(String sql){
        var m=DROP_TABLE.matcher(sql);
        return m.matches()?bare(m.group("tbl")):null;
    }
    record TableRename(String source,String destination){}
    static TableRename tableRename(String sql){
        var m=TABLE_RENAME.matcher(sql);
        if(!m.matches())m=STANDALONE_RENAME.matcher(sql);
        return m.matches()?new TableRename(bare(m.group("tbl")),bare(m.group("dest"))):null;
    }
    record Change(Op op,String table,String index,String old,String parts,Evidence.Span span){}
    private static String bare(String s){return s.replace("`","");}
    static Change change(String sql){
        for(var shape:SHAPES){
            var m=shape.syntax.matcher(sql);
            if(!m.matches())continue;
            return new Change(shape.op,bare(m.group("tbl")),bare(m.group("idx")),shape.op==Op.RENAME?bare(m.group("old")):null,shape.op==Op.ADD?m.group("parts").strip():null,
                    new Evidence.Span(m.start("idx"),m.end("idx")));
        }
        return null;
    }
    private static TreeSet<String> names(){return new TreeSet<>(String.CASE_INSENSITIVE_ORDER);}
    // Only classify a duplicate seen by the CREATE AST. Use original tokens solely for its exact name span.
    private static Step duplicateDeclared(CreateTable table,List<net.sf.jsqlparser.parser.Token> tokens,int ordinal,String target){
        var seen=names();var dup=names();
        for(var idx:SelectGuard.list(table.getIndexes())){
            String name=idx.getName();
            if(name!=null && Set.of("KEY","INDEX","UNIQUE","UNIQUE KEY","UNIQUE INDEX")
                    .contains(Objects.toString(idx.getType(),"").toUpperCase(Locale.ROOT))&&!seen.add(bare(name)))dup.add(bare(name));
        }
        if(dup.isEmpty())return null;
        seen.clear();int depth=0;
        for(int i=0;i<tokens.size();i++){
            String token=tokens.get(i).image;
            boolean start=depth==0&&token.equals("(")||depth==1&&token.equals(",");
            if(token.equals("("))depth++;else if(token.equals(")"))depth--;
            if(!start||depth!=1)continue;
            int j=i+1;
            if(j<tokens.size()&&tokens.get(j).image.equalsIgnoreCase("UNIQUE"))j++;
            boolean unique=j!=i+1;
            if(j<tokens.size()&&(tokens.get(j).image.equalsIgnoreCase("KEY")||tokens.get(j).image.equalsIgnoreCase("INDEX")))j++;
            else if(!unique)continue;
            if(j+1>=tokens.size()||!tokens.get(j+1).image.equals("("))continue;
            var id=tokens.get(j);String name=bare(id.image);
            if(dup.contains(name)&&!seen.add(name))return new Step(ordinal,target,name,"DUPLICATE_INDEX_NAME",
                    new Evidence.Span(id.absoluteBegin-1,id.absoluteEnd-1));
        }
        return null;
    }
    private static Set<String> declared(CreateTable t){
        if(t.getSelect()!=null||t.getLikeTable()!=null||SelectGuard.list(t.getColumnDefinitions()).isEmpty())return null;
        var result=names();
        for(var c:t.getColumnDefinitions()){
            var specs=SelectGuard.list(c.getColumnSpecs());
            for(int i=0;i<specs.size();i++){
                String token=specs.get(i);
                if(token.equalsIgnoreCase("KEY")&&i>0&&specs.get(i-1).equalsIgnoreCase("PRIMARY")){
                    if(!result.add("PRIMARY"))return null;
                }else if(token.equalsIgnoreCase("UNIQUE")||token.equalsIgnoreCase("REFERENCES")||token.equalsIgnoreCase("KEY"))return null;
            }
        }
        for(var idx:SelectGuard.list(t.getIndexes())){
            String kind=Objects.toString(idx.getType(),"").toUpperCase(Locale.ROOT);
            if(kind.equals("PRIMARY KEY")){if(!result.add("PRIMARY"))return null;continue;}
            if(!Set.of("KEY","INDEX","UNIQUE","UNIQUE INDEX","UNIQUE KEY").contains(kind)||idx.getName()==null
                    ||!idx.getName().matches(ID)||!result.add(bare(idx.getName())))return null;
        }
        return result;
    }
    public static List<Step> review(List<String> statements){
        return AlterMerger.ordered(statements,false,false).indexNameHistory();
    }
    static final class Projection {
        private final Map<String,Set<String>> state=new HashMap<>();
        private final List<Step> rows=new ArrayList<>();
        private boolean failed;
        void accept(String sql,net.sf.jsqlparser.statement.Statement ast,List<net.sf.jsqlparser.parser.Token> tokens){
            int i=rows.size();
            if(failed){rows.add(new Step(i,null,null,"PRIOR_STEP_FAILED",null));return;}
            var create=CREATE.matcher(sql);
            if(ast instanceof CreateTable table && create.lookingAt()){
                String target=bare(create.group("tbl"));
                // Table-name comparison is server-specific. Never carry stale mixed-case aliases.
                state.keySet().removeIf(k->k.equalsIgnoreCase(target)&&!k.equals(target));
                if(state.containsKey(target)){rows.add(new Step(i,target,null,"TABLE_ALREADY_DECLARED",null));failed=true;return;}
                var duplicate=duplicateDeclared(table,tokens,i,target);
                if(duplicate!=null){rows.add(duplicate);failed=true;return;}
                var keys=declared(table);if(keys!=null)state.put(target,keys);
                rows.add(new Step(i,target,null,keys==null?"DDL_SHAPE_NOT_PROJECTED":"DECLARED_TABLE",null));return;
            }
            var dropped=droppedTable(sql);
            if(dropped!=null){
                failed=state.remove(dropped)==null;
                rows.add(new Step(i,dropped,null,failed?"TABLE_NOT_DECLARED":"TABLE_DROPPED",null));
                return;
            }
            var rename=tableRename(sql);
            if(rename!=null){
                String src=rename.source(),dest=rename.destination();
                var keys=state.get(src);
                if(keys==null || src.equalsIgnoreCase(dest) || state.keySet().stream().anyMatch(dest::equalsIgnoreCase)){
                    state.clear();rows.add(new Step(i,src,null,"TABLE_RENAME_NOT_CONFIRMED",null));
                }else{
                    state.remove(src);state.put(dest,keys);rows.add(new Step(i,dest,null,"TABLE_RENAMED",null));
                }
                return;
            }
            var c=change(sql);
            if(c==null){state.clear();rows.add(new Step(i,null,null,"DDL_SHAPE_NOT_PROJECTED",null));return;}
            state.keySet().removeIf(k->k.equalsIgnoreCase(c.table)&&!k.equals(c.table));
            var keys=state.get(c.table);String reason;
            if(keys==null)reason="HISTORY_NOT_CONFIRMED";
            else if((c.op==Op.RENAME&&!keys.contains(c.old))||(c.op==Op.DROP&&!keys.contains(c.index))){reason="INDEX_NOT_DECLARED";failed=true;}
            else if(c.op==Op.RENAME&&c.old.equalsIgnoreCase(c.index)){state.remove(c.table);reason="RENAME_CASE_NOT_PROJECTED";}
            else if(c.op!=Op.DROP&&keys.contains(c.index)){reason="DUPLICATE_INDEX_NAME";failed=true;}
            else switch(c.op){
                case ADD->{keys.add(c.index);reason="INDEX_ADDED";}
                case DROP->{keys.remove(c.index);reason="INDEX_DROPPED";}
                case RENAME->{keys.remove(c.old);keys.add(c.index);reason="INDEX_RENAMED";}
                default->throw new AssertionError();
            }
            rows.add(new Step(i,c.table,c.index,reason,c.span));
        }
        List<Step> steps(){return List.copyOf(rows);}
    }
    static MysqlAdvisor.PreparedMetadataAudit prepareInstalled(String sql){
        if(sql==null||sql.length()>10000)return null;
        var c=change(sql);
        if(c==null||c.op!=Op.ADD)return null;
        OfflineInput.mutation(sql); // validate whole statement before any JDBC
        return conn->{
            if(MetadataReader.persistentDefinition(conn,new String[]{c.table}).isEmpty())throw new IllegalArgumentException("持久表身份未确认");
            boolean occupied=false,visible=false;
            try(var s=conn.createStatement();var r=s.executeQuery("SHOW INDEX FROM "+MetadataReader.quoteNames(c.table))){
                while(r.next()){
                    String name=r.getString("Key_name");
                    if(name==null||name.isBlank())throw new IllegalArgumentException("索引字典不完整");
                    visible=true;if(name.equalsIgnoreCase(c.index))occupied=true;
                }
            }catch(SQLException e){throw new IllegalArgumentException("索引字典不可用",e);}
            if(!visible)throw new IllegalArgumentException("未看到任何索引，不能确认名字可用");
            if(!occupied)return List.of();
            var location=Evidence.sql(c.span,"duplicate_index_name",sql.substring(c.span.start(),c.span.end()),"identifier");
            return List.of(new Finding("IDX.001",Finding.Severity.WARNING,"拟新增索引名已被当前持久表占用。",
                    List.of(location),"使用未占用的名字，或核对既有索引是否已满足需求；这是字典诊断，不是执行 DDL 得到的 1061。"));
        };
    }
}
