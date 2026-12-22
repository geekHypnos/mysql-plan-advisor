package advisor.cli;

import advisor.core.ExistingIndexReport;
import advisor.core.ExistingIndexReport.Part;
import advisor.core.MysqlAdvisor;
import java.sql.*;
import java.util.*;

/** Private comparison material only. Never serialize the proof into public reports. */
final class CloneChecks {
    private static final String IDENTITY="TARGET_IDENTITY_MISMATCH", SESSION="SESSION_MISMATCH",
            UNSUPPORTED="SCHEMA_COMPARISON_UNSUPPORTED", DELTA="INDEX_DELTA_MISMATCH";
    static final class Rejected extends SQLException {
        private Rejected(String code){super(code);}
    }
    private static void require(boolean condition,String code)throws Rejected{
        if(!condition)throw new Rejected(code);
    }
    record Key(String name,boolean ordinary,List<Part> parts){
        Key{parts=List.copyOf(parts);}
        String clause(){
            String label=name.equals("PRIMARY")?"PRIMARY KEY":(ordinary?"KEY ":"UNIQUE KEY ")+"`"+name+"`";
            var columns=new StringJoiner(",",label+" (",")");
            for(var part:parts)columns.add("`"+part.column()+"`"+(part.prefixLength()==null?"":"("+part.prefixLength()+")")
                    +(part.direction().equals("D")?" DESC":""));
            return columns.toString();
        }
    }
    record Definition(String table,List<String> columns,String options,List<Key> keys){
        Definition{columns=List.copyOf(columns);keys=List.copyOf(keys);}
    }
    record Proof(long baseId,long indexedId,String baseSchema,String indexedSchema,List<String> identity,List<String> settings,
                 Definition base,Definition indexed,String firstColumn){
        boolean sameBaseline(Proof other){
            return other!=null && baseSchema.equals(other.baseSchema) && indexedSchema.equals(other.indexedSchema)
                    && identity.equals(other.identity) && settings.equals(other.settings)
                    && base.equals(other.base) && indexed.equals(other.indexed) && firstColumn.equals(other.firstColumn);
        }
        Proof{identity=List.copyOf(identity);settings=List.copyOf(settings);}
    }
    private record Session(long id,List<String> identity,List<String> settings){}
    private static boolean name(String value){
        return value!=null && value.matches("[A-Za-z_][A-Za-z_0-9]{0,63}");
    }
    private static final List<String> SETTINGS=List.of("@@sql_mode","@@time_zone","@@character_set_client",
            "@@character_set_connection","COALESCE(@@character_set_results,'<NULL>')","@@collation_connection",
            "@@optimizer_switch","@@information_schema_stats_expiry","@@eq_range_index_dive_limit",
            "@@optimizer_search_depth","@@optimizer_prune_level","@@range_optimizer_max_mem_size",
            "@@max_execution_time","@@sql_quote_show_create","@@sql_select_limit","@@collation_database",
            // Since 8.0.30 both SHOW and the catalog can hide a generated invisible primary key.
            "1 /*!80030 * @@session.show_gipk_in_create_table_and_information_schema */");
    private static Session session(Connection c,String schema)throws SQLException{
        String sql="SELECT DATABASE(),CURRENT_USER(),CURRENT_ROLE(),@@server_uuid,VERSION(),CONNECTION_ID(),"+
                "@@session.transaction_read_only+0,@@session.transaction_isolation,"+String.join(",",SETTINGS);
        try(var s=c.createStatement();var r=s.executeQuery(sql)){
            require(r.next() && schema.equals(r.getString(1)),IDENTITY);
            var account=r.getString(2);var uuid=r.getString(4);var version=r.getString(5);long id=r.getLong(6);
            require(id>0 && account!=null && !account.isBlank() && uuid!=null && !uuid.isBlank()
                    && version!=null && !version.isBlank(),IDENTITY);
            require("NONE".equals(r.getString(3)) && r.getInt(7)==1,"TARGET_NOT_READ_ONLY");
            require("REPEATABLE-READ".equals(r.getString(8)),SESSION);
            var settings=new ArrayList<String>();
            for(int i=0;i<SETTINGS.size();i++){
                String value=r.getString(i+9);
                require(value!=null,SESSION);
                settings.add(value);
            }
            require("1".equals(settings.getLast()),UNSUPPORTED);
            require(!r.next(),IDENTITY);
            return new Session(id,List.of(account,uuid,version),settings);
        }
    }
    static Proof check(Connection base,Connection indexed,String baseSchema,String indexedSchema,String table,String index)throws SQLException{
        require(baseSchema!=null && indexedSchema!=null && !baseSchema.equalsIgnoreCase(indexedSchema),IDENTITY);
        require(name(table) && name(index),UNSUPPORTED);
        var a=session(base,baseSchema);var b=session(indexed,indexedSchema);
        require(a.id()!=b.id() && a.identity().equals(b.identity()),IDENTITY);
        require(a.settings().equals(b.settings()),SESSION);
        // Hold both MDLs for the lifetime of the caller's snapshots before reading definitions.
        for(var c:List.of(base,indexed)){
            try(var s=c.createStatement();var r=s.executeQuery("SELECT 1 FROM `"+table+"` LIMIT 0")){
                require(!r.next(),UNSUPPORTED);
            }
        }
        var left=read(base,table);var right=read(indexed,table);
        return new Proof(a.id(),b.id(),baseSchema,indexedSchema,a.identity(),a.settings(),left,right,delta(left,right,index));
    }
    private static final String WHERE=" WHERE table_schema=DATABASE() AND table_name=?"+
            " AND CAST(table_schema AS BINARY)=CAST(DATABASE() AS BINARY) AND CAST(table_name AS BINARY)=CAST(? AS BINARY)";
    private static Definition read(Connection c,String table)throws SQLException{
        String ddl;
        try(var s=c.createStatement();var r=s.executeQuery("SHOW CREATE TABLE `"+table+"`")){
            require(r.next() && table.equals(r.getString(1)),UNSUPPORTED);
            ddl=r.getString(2);
            require(ddl!=null && ddl.startsWith("CREATE TABLE ") && !r.next(),UNSUPPORTED);
        }
        var columns=new ArrayList<String>();
        try(var s=c.prepareStatement("SELECT column_name,ordinal_position,extra,generation_expression,privileges FROM information_schema.columns"+
                WHERE+" ORDER BY ordinal_position")){
            s.setString(1,table);s.setString(2,table);
            try(var r=s.executeQuery()){
                while(r.next()){
                    String col=r.getString(1),extra=r.getString(3),privileges=r.getString(5);
                    require(name(col) && r.getInt(2)==columns.size()+1 && extra!=null && !extra.contains("INVISIBLE")
                            && "".equals(r.getString(4)) && privileges!=null && Arrays.asList(privileges.split(",")).contains("select"),UNSUPPORTED);
                    columns.add(col);
                }
            }
        }
        var keys=keys(c,table);
        // Existing review considers a keyless catalog incomplete. For that case prove
        // absence directly by exhausting every canonical SHOW line against the columns.
        if(!keys.isEmpty()){
            var review=new MysqlAdvisor().reviewExistingIndexes(c,table);
            var ordinary=new HashMap<String,List<Part>>();
            for(var key:keys)if(key.ordinary())ordinary.put(key.name(),key.parts());
            require(review.status()==ExistingIndexReport.Status.COMPLETE && ordinary.equals(review.ordinaryKeys()),UNSUPPORTED);
        }
        return definition(table,ddl,columns,keys);
    }
    private static List<Key> keys(Connection c,String table)throws SQLException{
        var keys=new ArrayList<Key>();
        String sql="SELECT index_name,non_unique,index_type,is_visible,seq_in_index,column_name,collation,sub_part,expression"+
                " FROM information_schema.statistics"+WHERE+" ORDER BY index_name,seq_in_index";
        try(var s=c.prepareStatement(sql)){
            s.setString(1,table);s.setString(2,table);
            try(var r=s.executeQuery()){
                String previous=null;boolean ordinary=false;
                var parts=new ArrayList<Part>();
                while(r.next()){
                    String key=r.getString(1),nonUnique=r.getString(2),col=r.getString(6),direction=r.getString(7);
                    require(name(key) && ("0".equals(nonUnique)||"1".equals(nonUnique)) && name(col)
                            && "BTREE".equals(r.getString(3)) && "YES".equals(r.getString(4)) && r.getString(9)==null
                            && ("A".equals(direction)||"D".equals(direction)),UNSUPPORTED);
                    if(!key.equals(previous)){
                        if(previous!=null)keys.add(new Key(previous,ordinary,parts));
                        previous=key;ordinary="1".equals(nonUnique);parts.clear();
                    }
                    require(ordinary=="1".equals(nonUnique) && r.getInt(5)==parts.size()+1,UNSUPPORTED);
                    int prefix=r.getInt(8);boolean full=r.wasNull();
                    require(full || prefix>0,UNSUPPORTED);
                    parts.add(new Part(col,direction,full?null:prefix));
                }
                if(previous!=null)keys.add(new Key(previous,ordinary,parts));
            }
        }
        return keys;
    }
    // Only canonical, one-line-per-item SHOW output. Keep column declarations and
    // options verbatim; never search comments or expressions for a removable key.
    static Definition definition(String table,String ddl,List<String> columns,List<Key> keys)throws Rejected{
        String[] lines=ddl.split("\n",-1);
        require(!columns.isEmpty() && lines.length==columns.size()+keys.size()+2 && lines[0].equals("CREATE TABLE `"+table+"` (")
                && !ddl.contains("/*!") && !ddl.contains(" GENERATED ALWAYS AS "),UNSUPPORTED);
        String options=lines[lines.length-1];
        require(options.startsWith(") ENGINE=InnoDB ") && !options.contains(" PARTITION BY "),UNSUPPORTED);
        options=options.replaceFirst("^\\) ENGINE=InnoDB AUTO_INCREMENT=[0-9]+ ",") ENGINE=InnoDB ");
        var expected=new HashMap<String,Key>();
        for(var k:keys){
            require(!k.parts().isEmpty() && !(k.name().equals("PRIMARY") && k.ordinary())
                    && k.parts().stream().allMatch(p->columns.contains(p.column())) && expected.put(k.clause(),k)==null,UNSUPPORTED);
        }
        var ordered=new ArrayList<Key>();
        var declarations=new ArrayList<String>();
        for(int i=0;i<lines.length-2;i++){
            String line=lines[i+1];
            require(line.startsWith("  ") && line.endsWith(",")==(i<lines.length-3),UNSUPPORTED);
            String item=line.substring(2,line.length()-(line.endsWith(",")?1:0));
            if(i<columns.size()){
                require(item.startsWith("`"+columns.get(i)+"` "),UNSUPPORTED);
                declarations.add(item);
            }else{
                Key key=expected.remove(item);
                require(key!=null,UNSUPPORTED);
                ordered.add(key);
            }
        }
        return new Definition(table,declarations,options,ordered);
    }
    static String delta(Definition left,Definition right,String index)throws Rejected{
        require(left.table().equals(right.table()) && left.columns().equals(right.columns())
                && left.options().equals(right.options()),"SCHEMA_MISMATCH");
        var retained=new ArrayList<>(right.keys());
        var added=retained.stream().filter(k->k.name().equals(index)).findFirst().orElseThrow(()->new Rejected(DELTA));
        retained.remove(added);
        require(retained.equals(left.keys()) && retained.stream().noneMatch(k->index.equalsIgnoreCase(k.name()))
                && added.ordinary() && added.parts().stream().allMatch(p->p.prefixLength()==null && p.direction().equals("A")),DELTA);
        for(var k:retained){
            int n=added.parts().size();
            require(k.parts().size()<n || !k.parts().subList(0,n).equals(added.parts()),"EXISTING_PREFIX_COVERS");
        }
        return added.parts().getFirst().column();
    }
}
