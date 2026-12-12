package advisor.core;

import java.sql.*;
import net.sf.jsqlparser.schema.Column;
import java.util.*;

record MetadataReader(Map<String,Map<String,String>> types, Map<String,List<List<KeyPart>>> indexes,List<String> warnings,
                      Map<String,Set<String>> nullableColumns,Map<String,Map<String,IndexWidth>> widths,Map<String,SamplingKeys> samplingKeys,
                      Map<String,Map<String,TextDomain>> textDomains,Map<String,String> definitions,Map<String,KeyBudget> keyBudgets) {
    record TextDomain(String charset,String collation){
        static final TextDomain UNKNOWN=new TextDomain(null,null);
        static boolean different(String a,String b){
            return a!=null && !a.isBlank() && b!=null && !b.isBlank() && !a.equalsIgnoreCase(b);
        }
        boolean conflicts(TextDomain peer){return different(charset,peer.charset) || different(collation,peer.collation);}
    }
    record KeyBudget(int part,int total,boolean confirmed){
        static final KeyBudget UNKNOWN=new KeyBudget(767,768,false);
        static KeyBudget from(String format,String page){
            int total=switch(Objects.toString(page,"")){
                case "4096"->768;case "8192"->1536;case "16384","32768","65536"->3072;default->0;};
            if(total==0 || format==null)return UNKNOWN;
            return switch(format.toUpperCase(Locale.ROOT)){
                case "COMPACT","REDUNDANT"->new KeyBudget(767,total,true);
                case "DYNAMIC","COMPRESSED"->new KeyBudget(total,total,true);
                default->UNKNOWN;
            };
        }
    }
    record SamplingKeys(Set<String> nonNull,Set<String> nullable){}
    record BoundColumn(String name,String type,TextDomain text){}
    BoundColumn boundColumn(QueryFacts.Ref ref){
        if(ref==null || ref.status()!=QueryFacts.Status.BOUND || ref.owner()==null || ref.owner().table()==null)return null;
        String table=ref.owner().table();
        for(var e:types.getOrDefault(table,Map.of()).entrySet()){
            if(e.getKey().equalsIgnoreCase(ref.node().getColumnName()) && !e.getValue().isBlank())
                return new BoundColumn(e.getKey(),e.getValue().toLowerCase(Locale.ROOT),
                        textDomains.getOrDefault(table,Map.of()).getOrDefault(e.getKey(),TextDomain.UNKNOWN));
        }
        return null;
    }
    Map<Column,BoundColumn> boundColumns(QueryFacts facts){
        var result=new IdentityHashMap<Column,BoundColumn>();
        for(var ref:facts.refs()){
            var col=boundColumn(ref);
            if(col!=null)result.put(ref.node(),col);
        }
        return result;
    }
    record KeyPart(String name,Integer prefix,String direction){
        boolean covers(String column,Integer needed){
            return column.equals(name) && (prefix==null || needed!=null && prefix>=needed);
        }
    }
    MetadataReader(Map<String,Map<String,String>> types,Map<String,List<List<String>>> indexes,List<String> warnings,
                   Map<String,Set<String>> nullable){
        this(types,fullParts(indexes),warnings,nullable,Map.of(),Map.of(),Map.of(),Map.of(),Map.of());
    }
    private static Map<String,List<List<KeyPart>>> fullParts(Map<String,List<List<String>>> keys){
        var out=new HashMap<String,List<List<KeyPart>>>();
        keys.forEach((t,ks)->out.put(t,ks.stream().map(k->k.stream().map(c->new KeyPart(c,null,"A")).toList()).toList()));
        return out;
    }
    MetadataReader(Map<String,Map<String,String>> types,Map<String,List<List<String>>> indexes,List<String> warnings){
        this(types,indexes,warnings,Map.of());
    }
    static final MetadataReader EMPTY=new MetadataReader(Map.of(),Map.of(),List.of());
    Map<String,Set<String>> columns(){
        var result=new HashMap<String,Set<String>>();
        types.forEach((t,cols)->result.put(t,cols.keySet()));
        return result;
    }
    private enum Purpose { ANALYZE, SAMPLE, REWRITE, COMPARISON }
    static MetadataReader read(Connection c,Set<String> tables,boolean grouped) {
        return read(c,tables,Purpose.ANALYZE,grouped);
    }
    static MetadataReader forSampling(Connection c,Set<String> tables)throws SQLException{return readChecked(c,tables,Purpose.SAMPLE,false);}
    static MetadataReader readColumns(Connection c,String table){return read(c,Set.of(table),Purpose.REWRITE,false);}
    static MetadataReader rewriteColumns(Connection c,Set<String> tables){return read(c,tables,Purpose.REWRITE,false);}
    static MetadataReader forComparisons(Connection c,Set<String> tables){return read(c,tables,Purpose.COMPARISON,false);}
    private static MetadataReader read(Connection c,Set<String> tables,Purpose purpose,boolean retainDefinitions){
        try{return readChecked(c,tables,purpose,retainDefinitions);}
        catch(SQLException impossible){throw new IllegalStateException("Unexpected checked metadata failure",impossible);}
    }
    private static MetadataReader readChecked(Connection c,Set<String> tables,Purpose purpose,boolean retainDefinitions)throws SQLException{
        boolean inspectUnique=purpose==Purpose.SAMPLE,includeIndexes=inspectUnique || purpose==Purpose.ANALYZE;
        boolean includeText=purpose!=Purpose.REWRITE;
        var types=new HashMap<String,Map<String,String>>();
        var definitions=new HashMap<String,String>();
        var indexes=new HashMap<String,List<List<KeyPart>>>();
        var widths=new HashMap<String,Map<String,IndexWidth>>();
        var budgets=new HashMap<String,KeyBudget>();
        var nullable=new HashMap<String,Set<String>>();
        var warnings=new ArrayList<String>();
        var domains=new HashMap<String,Map<String,TextDomain>>();
        var unique=new HashMap<String,SamplingKeys>();
        for(var name:new TreeSet<>(tables)){
            var parts=name.split("\\.",2);
            String schema=parts.length==2?parts[0]:null, table=parts[parts.length-1];
            // SHOW resolves the same session-local name as the user's statement.
            // information_schema alone cannot distinguish a shadowing temporary table.
            Optional<String> definition;
            try{definition=checkedPersistentDefinition(c,parts);}
            catch(SQLException unavailable){
                if(inspectUnique)TraditionalPlan.Capture.rethrowSessionFailure(unavailable);
                definition=Optional.empty();
            }
            if(definition.isEmpty()){
                warnings.add(name+": 无法确认当前会话对象为持久基础表；跳过依赖该表元数据的诊断与建议");
                continue;
            }
            if(retainDefinitions)definitions.put(name,definition.get());
            // Keep the indexable dictionary predicates, then verify exact spelling. A
            // case/accent-insensitive catalog must not mix sibling schemas or tables.
            String where=" WHERE table_schema=COALESCE(?,DATABASE()) AND table_name=?"+
                    " AND CAST(CONVERT(table_schema USING utf8mb4) AS BINARY)=CAST(CONVERT(COALESCE(?,DATABASE()) USING utf8mb4) AS BINARY)"+
                    " AND CAST(CONVERT(table_name USING utf8mb4) AS BINARY)=CAST(CONVERT(? USING utf8mb4) AS BINARY)";
            String sizes=includeIndexes?",character_maximum_length,character_octet_length,numeric_precision,numeric_scale,datetime_precision,"+
                    "CASE WHEN data_type IN ('tinytext','text','mediumtext','longtext') THEN "+
                    "(SELECT cs.maxlen FROM information_schema.character_sets cs WHERE cs.character_set_name=c.character_set_name) END,"+
                    "CASE WHEN data_type IN ('enum','set','bit') THEN column_type END":"";
            if(includeText)sizes+=",character_set_name,collation_name";
            if(includeIndexes)sizes+=",(SELECT t.row_format FROM information_schema.tables t WHERE t.table_schema=c.table_schema"+
                    " AND t.table_name=c.table_name AND BINARY t.table_schema=BINARY c.table_schema"+
                    " AND BINARY t.table_name=BINARY c.table_name AND t.engine='InnoDB'),@@innodb_page_size";
            try(var s=c.prepareStatement("SELECT column_name,data_type,is_nullable"+sizes+" FROM information_schema.columns c"+where)){
                bindDictionaryIdentity(s,schema,table);
                var cols=new HashMap<String,String>();
                var allowsNull=new HashSet<String>();
                var notNull=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
                var text=new HashMap<String,TextDomain>();
                var lengths=new HashMap<String,IndexWidth>();
                try(var r=s.executeQuery()){while(r.next()){
                    if(includeIndexes && cols.isEmpty())budgets.put(name,KeyBudget.from(r.getString(13),r.getString(14)));
                    String col=r.getString(1);
                    if(col==null || col.isBlank())throw new SQLException("missing column identity");
                    // Keep the name in scope even if its type is unknown; do not bind to another table.
                    cols.put(col,Objects.toString(r.getString(2),""));
                    if(includeText){
                        String cs=r.getString(includeIndexes?11:4),co=r.getString(includeIndexes?12:5);
                        if(cs!=null || co!=null)text.put(col,new TextDomain(cs,co));
                    }
                    if(includeIndexes)lengths.put(col,IndexWidth.of(cols.get(col),r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9),
                            IndexWidth.packed(cols.get(col))?r.getString(10):null));
                    String isNullable=r.getString(3);
                    if("YES".equalsIgnoreCase(isNullable))allowsNull.add(col);
                    if(inspectUnique && "NO".equalsIgnoreCase(isNullable))notNull.add(col);
                }}
                if(inspectUnique)samplingKeys(definition.get(),notNull,allowsNull).ifPresent(keys->unique.put(name,keys));
                domains.put(name,Map.copyOf(text));
                widths.put(name,Map.copyOf(lengths));
                nullable.put(name,Set.copyOf(allowsNull));
                if(cols.containsValue(""))warnings.add(name+": 部分列缺少类型元数据，不推断其比较类型");
                if(cols.isEmpty())warnings.add(name+": 列元数据不可见");
                else types.put(name,Map.copyOf(cols));
            }catch(SQLException e){if(inspectUnique)TraditionalPlan.Capture.rethrowSessionFailure(e);warnings.add(name+": 无法读取列元数据");}
            if(!includeIndexes)continue;
            try(var s=c.prepareStatement("SELECT index_name,column_name,sub_part,collation FROM information_schema.statistics"+where+
                    " AND index_type='BTREE' AND is_visible='YES' ORDER BY index_name,seq_in_index")){
                bindDictionaryIdentity(s,schema,table);
                var keys=new LinkedHashMap<String,List<KeyPart>>();
                try(var r=s.executeQuery()){while(r.next()){
                    var key=keys.computeIfAbsent(r.getString(1),k->new ArrayList<>());
                    String col=r.getString(2);
                    String sub=r.getString(3);
                    key.add(new KeyPart(col,sub==null?null:Integer.valueOf(sub),r.getString(4)));
                }}
                indexes.put(name,List.copyOf(keys.values()));
            }catch(SQLException e){if(inspectUnique)TraditionalPlan.Capture.rethrowSessionFailure(e);warnings.add(name+": 无法读取索引元数据");}
        }
        return new MetadataReader(types,indexes,warnings,nullable,widths,unique,domains,Map.copyOf(definitions),Map.copyOf(budgets));
    }
    private static void bindDictionaryIdentity(PreparedStatement st,String schema,String table)throws SQLException{
        st.setString(1,schema);st.setString(2,table);st.setString(3,schema);st.setString(4,table);
    }
    // Absence means even the local storage engine is unproven: don't probe its data.
    private static Optional<SamplingKeys> samplingKeys(String ddl,Set<String> notNull,Set<String> allowsNull){
        var nullable=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var result=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        if(ddl.contains("/*!"))return Optional.empty();
        try{
            if(OfflineInput.single(ddl) instanceof net.sf.jsqlparser.statement.create.table.CreateTable table && TableUniqueness.innodb(table)){
                for(var key:TableUniqueness.keys(table))if(key.columns().size()==1){
                    String col=key.columns().getFirst();
                    if(key.primary() || notNull.contains(col))result.add(col);
                    else if(allowsNull.contains(col))nullable.add(col);
                }
                return Optional.of(new SamplingKeys(result,nullable));
            }
        }catch(IllegalArgumentException unsupported){/* No proof of local storage. */}
        return Optional.empty();
    }
    static boolean persistentTable(Connection c,String[] parts){
        return persistentDefinition(c,parts).isPresent();
    }
    static Optional<String> persistentDefinition(Connection c,String[] parts){
        try{return checkedPersistentDefinition(c,parts);}
        catch(SQLException unavailable){return Optional.empty();}
    }
    private static Optional<String> checkedPersistentDefinition(Connection c,String[] parts)throws SQLException{
        for(String part:parts)if(!validName(part) || !part.matches("[A-Za-z_][A-Za-z_0-9]*"))return Optional.empty();
        return checkedCatalogDefinition(c,parts);
    }
    static boolean validName(String s){
        return s!=null && !s.isEmpty() && s.length()<=64 && s.chars().noneMatch(ch->ch==0 || Character.isSurrogate((char)ch));
    }
    static String quoteNames(String... parts){
        var result=new StringJoiner(".");
        for(String p:parts){
            if(!validName(p))throw new IllegalArgumentException("Invalid MySQL identifier");
            result.add("`"+p.replace("`","``")+"`");
        }
        return result.toString();
    }
    static Optional<String> persistentCatalogDefinition(Connection c,String... parts){
        try{return checkedCatalogDefinition(c,parts);}
        catch(SQLException unavailable){return Optional.empty();}
    }
    static Optional<String> checkedCatalogDefinition(Connection c,String... parts)throws SQLException{
        String qualified=quoteNames(parts);
        try(var s=c.createStatement();var r=s.executeQuery("SHOW CREATE TABLE "+qualified)){
            if(!r.next())return Optional.empty();
            String ddl=r.getString(2);
            // Deliberately not a DDL parser. TEMPORARY, VIEW and unknown forms fail closed.
            return Optional.ofNullable(ddl).filter(sddl->sddl.startsWith("CREATE TABLE "));
        }
    }
}
