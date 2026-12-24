package advisor.core;

import java.util.*;
import java.util.regex.*;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** Observe the conditional catalog immediately after a specific input statement. No connection API. */
public record OrderedIndexProbe(int afterStatement,String query,AnalyzeOptions options){
    public record Result(String reasonCode,int afterStatement,Integer stoppedAt,List<IndexCandidate> candidates){
        public Result{candidates=List.copyOf(candidates);}
        public Integer correspondingMysqlErrno(){return switch(reasonCode){
            case "COLUMN_ALREADY_DECLARED" -> 1060;
            case "INDEX_NAME_ALREADY_DECLARED" -> 1061;
            case "TABLE_ALREADY_DECLARED" -> 1050;
            case "DROP_TARGET_NOT_DECLARED" -> 1091;
            default -> null;
        };}
    }
    public record Batch(OrderedDdlReview ddl,Result probe){}
    public OrderedIndexProbe{
        if(afterStatement<0||afterStatement>=128||query==null||query.isBlank()||query.length()>10000||options==null)
            throw new IllegalArgumentException("无效的有序查询或位置");
    }
    public Result review(List<String> statements){return reviewBatch(statements,false,false).probe();}
    public Batch reviewBatch(List<String> statements,boolean merge,boolean consent){
        if(statements==null||afterStatement>=statements.size())throw new IllegalArgumentException("查询检查点超出 DDL 数组");
        var catalog=new Catalog();
        var ddl=AlterMerger.ordered(statements,merge,consent,(i,sql,ast)->{
            if(i<=afterStatement&&catalog.failure==null){
                catalog.failure=catalog.apply(sql,ast);
                if(catalog.failure!=null)catalog.stoppedAt=i;
            }
        });
        return new Batch(ddl,inspect(catalog));
    }
    private Result inspect(Catalog c){
        if(c.failure!=null)return new Result(c.failure,afterStatement,c.stoppedAt,List.of());
        List<ParsedQuery> branches;
        try{branches=SelectGuard.parseForIndexHints(query);}
        catch(IllegalArgumentException bad){return new Result("QUERY_SHAPE_NOT_PROJECTED",afterStatement,null,List.of());}
        for(var branch:branches)for(String t:branch.physicalTables())
            if(!t.equalsIgnoreCase("DUAL")&&!c.tables.containsKey(t))return new Result("TABLE_NOT_DECLARED",afterStatement,null,List.of());
        var meta=c.metadata();var facts=ColumnResolver.resolve(branches,meta.columns());
        if(facts.refs().stream().anyMatch(r->Set.of(QueryFacts.Status.UNKNOWN,QueryFacts.Status.AMBIGUOUS,QueryFacts.Status.SOURCE_ONLY).contains(r.status())))
            return new Result("COLUMN_NOT_BOUND",afterStatement,null,List.of());
        var suggestions=IndexAdvisor.suggest(facts,meta,options);
        return new Result(suggestions.isEmpty()?"NO_NEW_CANDIDATE":"CANDIDATE_GENERATED",afterStatement,null,suggestions);
    }
    private static final String ID="(?:[a-z_][a-z0-9_]{0,63}|`[a-z_][a-z0-9_]{0,63}`)";
    private static final String TYPE="(?:tinyint|smallint|mediumint|int|integer|bigint|float|double|date|year)";
    private static final String DEF="("+ID+")\\s+("+TYPE+")(?:\\s+UNSIGNED)?(?:\\s+(NOT NULL|NULL))?(?:\\s+(PRIMARY KEY))?";
    private static final Pattern SIZED=Pattern.compile("(?i)("+ID+")\\s+(DECIMAL|NUMERIC|DATETIME|TIMESTAMP|TIME)(?:\\s*\\(\\s*([0-9]{1,2})(?:\\s*,\\s*([0-9]{1,2}))?\\s*\\))?(?:\\s+(NOT NULL|NULL))?");
    private static final Pattern TEXT=Pattern.compile("(?i)("+ID+")\\s+(VARCHAR|CHAR|BINARY|VARBINARY)\\s*\\(\\s*([1-9][0-9]{0,4})\\s*\\)(?:\\s+CHARACTER SET\\s+(utf8mb4|utf8mb3|utf8|ascii|latin1))?(?:\\s+COLLATE\\s+([a-z0-9_]+))?(?:\\s+(NOT NULL|NULL))?");
    private static final Pattern OPTIONS=Pattern.compile("(?i)(?:ENGINE\\s*=\\s*InnoDB)?(?:\\s*AUTO_INCREMENT\\s*=\\s*[0-9]{1,20})?(?:\\s*(?:DEFAULT\\s+)?(?:CHARSET|CHARACTER SET)\\s*=\\s*(utf8mb4|utf8mb3|utf8|ascii|latin1))?(?:\\s*COLLATE\\s*=\\s*([a-z0-9_]+))?");
    private static final Pattern COLUMN=Pattern.compile(DEF,Pattern.CASE_INSENSITIVE);
    private static final Pattern ALTER_COL=Pattern.compile("(?i)\\s*ALTER\\s+TABLE\\s+("+ID+")\\s+(ADD|MODIFY|DROP)\\s+(?:COLUMN\\s+)?(.+?)\\s*;?\\s*",Pattern.DOTALL);
    private static final Pattern RENAME_COLUMN=Pattern.compile("(?i)\\s*ALTER\\s+TABLE\\s+("+ID+")\\s+RENAME\\s+COLUMN\\s+("+ID+")\\s+TO\\s+("+ID+")\\s*;?\\s*");
    private static final Pattern CREATE=Pattern.compile("(?i)\\s*CREATE\\s+TABLE\\s+("+ID+")\\s*\\(");
    private static final Pattern PART=Pattern.compile("(?i)("+ID+")(?:\\s*\\(\\s*([1-9][0-9]{0,4})\\s*\\))?(?:\\s+(ASC|DESC))?");
    private static String bare(String id){return id.replace("`","");}
    private static final class Table {
        final Map<String,String> types=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final Set<String> nullable=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        final Map<String,List<MetadataReader.KeyPart>> keys=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final Map<String,IndexWidth> widths=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final Map<String,MetadataReader.TextDomain> domains=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        String charset,tableCollation;
        String occupancy(String column,boolean modify){
            if(types.containsKey(column)==modify)return null;
            return modify?"MODIFY_COLUMN_NOT_DECLARED":"COLUMN_ALREADY_DECLARED";
        }
        String definition(String source,boolean modify){
            // These trailing attributes of a canonical SHOW CREATE do not change key geometry.
            source=source.replaceFirst("(?i)\\s+AUTO_INCREMENT$","")
                    .replaceFirst("(?i)\\s+DEFAULT\\s+(?:NULL|-?[0-9]+)$","");
            var sized=SIZED.matcher(source);
            if(sized.matches()){
                String col=bare(sized.group(1)),ty=sized.group(2).toLowerCase(Locale.ROOT);if(ty.equals("numeric"))ty="decimal";
                String problem=occupancy(col,modify);if(problem!=null)return problem;
                if(modify&&keys.values().stream().flatMap(List::stream).anyMatch(k->k.name().equalsIgnoreCase(col)))return "INDEXED_TYPE_CHANGE_NOT_PROJECTED";
                boolean decimal=ty.equals("decimal");String n=sized.group(3),scale=sized.group(4);
                if(!decimal&&scale!=null)return "DDL_SHAPE_NOT_PROJECTED";
                var width=IndexWidth.of(ty,null,null,n==null?"10":n,scale==null?"0":scale,n==null?"0":n,null,null);
                if(width.bytes()==0)return "COLUMN_WIDTH_OR_DOMAIN_UNKNOWN";
                types.put(col,ty);widths.put(col,width);domains.remove(col);
                if("NOT NULL".equalsIgnoreCase(sized.group(5)))nullable.remove(col);else nullable.add(col);
                return null;
            }
            var text=TEXT.matcher(source);
            if(!text.matches()){
                var m=COLUMN.matcher(source);if(!m.matches())return "DDL_SHAPE_NOT_PROJECTED";
                String col=bare(m.group(1));String problem=occupancy(col,modify);if(problem!=null)return problem;
                if(modify&&keys.values().stream().flatMap(List::stream).anyMatch(k->k.name().equalsIgnoreCase(col)&&k.prefix()!=null))return "INDEXED_TYPE_CHANGE_NOT_PROJECTED";
                if(!column(m,modify))return "DDL_PRECONDITION_FAILED";
                widths.put(col,IndexWidth.of(types.get(col),null,null,null,null,null,null,null));domains.remove(col);return null;
            }
            String name=bare(text.group(1)),type=text.group(2).toLowerCase(Locale.ROOT);
            int n=Integer.parseInt(text.group(3));boolean binary=type.endsWith("binary");
            if(n>(type.startsWith("var")?65535:255))return "DECLARED_LENGTH_OUT_OF_RANGE";
            String problem=occupancy(name,modify);if(problem!=null)return problem;
            if(modify&&keys.values().stream().flatMap(List::stream).anyMatch(k->k.name().equalsIgnoreCase(name)))return "INDEXED_TYPE_CHANGE_NOT_PROJECTED";
            String cs=text.group(4)!=null?text.group(4):charset,coll=text.group(5);
            if(binary&&(text.group(4)!=null||coll!=null))return "DDL_SHAPE_NOT_PROJECTED";
            if(!binary&&cs==null)return "COLUMN_WIDTH_OR_DOMAIN_UNKNOWN";
            cs=binary?"binary":cs.toLowerCase(Locale.ROOT);
            if(!binary&&coll==null&&text.group(4)==null)coll=tableCollation;
            if(coll!=null&&!coll.toLowerCase(Locale.ROOT).startsWith(cs+"_"))return "COLUMN_WIDTH_OR_DOMAIN_UNKNOWN";
            int unit=switch(cs){case "utf8mb4"->4;case "utf8mb3","utf8"->3;default->1;};
            types.put(name,type);widths.put(name,IndexWidth.of(type,""+n,""+(n*unit),null,null,null,null,null));
            domains.put(name,new MetadataReader.TextDomain(cs,coll));
            if("NOT NULL".equalsIgnoreCase(text.group(6)))nullable.remove(name);else nullable.add(name);
            return null;
        }
        boolean column(Matcher m,boolean modify){
            String col=bare(m.group(1));if(types.containsKey(col)!=modify)return false;
            if(modify && (m.group(4)!=null||keys.getOrDefault("PRIMARY",List.of()).stream().anyMatch(k->k.name().equalsIgnoreCase(col))))return false;
            String type=m.group(2).toLowerCase(Locale.ROOT);
            types.put(col,type.equals("integer")?"int":type);
            if(m.group(4)!=null || "NOT NULL".equalsIgnoreCase(m.group(3)))nullable.remove(col);else nullable.add(col);
            return m.group(4)==null||key("PRIMARY",List.of(col));
        }
        boolean key(String name,List<String> input){
            if(input.isEmpty()||input.size()>16)return false;
            var parts=new ArrayList<MetadataReader.KeyPart>();var seen=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for(String raw:input){
                var m=PART.matcher(raw.strip());if(!m.matches())return false;
                String col=bare(m.group(1));if(!types.containsKey(col)||!seen.add(col))return false;
                String stored=types.keySet().stream().filter(col::equalsIgnoreCase).findFirst().orElseThrow();
                Integer prefix=m.group(2)==null?null:Integer.valueOf(m.group(2));
                if(prefix!=null){
                    var width=widths.getOrDefault(stored,IndexWidth.UNKNOWN);
                    if(width.bytesPerPrefixUnit()==0||(long)prefix*width.bytesPerPrefixUnit()>width.bytes())return false;
                }
                parts.add(new MetadataReader.KeyPart(stored,prefix,"DESC".equalsIgnoreCase(m.group(3))?"D":"A"));
            }
            if(keys.putIfAbsent(name,List.copyOf(parts))!=null)return false;
            if(name.equalsIgnoreCase("PRIMARY"))nullable.removeAll(seen);return true;
        }
    }
    private static final class Catalog {
        final Map<String,Table> tables=new HashMap<>();
        String failure;Integer stoppedAt;
        String apply(String sql,Statement ast){
            var h=CREATE.matcher(sql);
            if(ast instanceof CreateTable ddl&&h.lookingAt()){
                String name=bare(h.group(1));var table=new Table();
                if(tables.containsKey(name))return "TABLE_ALREADY_DECLARED";
                if(tables.keySet().stream().anyMatch(name::equalsIgnoreCase))return "TABLE_CASE_AMBIGUOUS";
                String opts=String.join(" ",SelectGuard.list(ddl.getTableOptionsStrings()));
                var options=OPTIONS.matcher(opts);
                if(ddl.getSelect()!=null||ddl.getLikeTable()!=null||!options.matches())return "DDL_SHAPE_NOT_PROJECTED";
                table.charset=options.group(1);table.tableCollation=options.group(2);
                if(table.tableCollation!=null&&(table.charset==null||!table.tableCollation.toLowerCase(Locale.ROOT).startsWith(table.charset.toLowerCase(Locale.ROOT)+"_")))return "COLUMN_WIDTH_OR_DOMAIN_UNKNOWN";
                for(var def:SelectGuard.list(ddl.getColumnDefinitions())){
                    String reason=table.definition(def.toString(),false);if(reason!=null)return reason;
                }
                if(table.types.isEmpty())return "DDL_SHAPE_NOT_PROJECTED";
                for(var idx:SelectGuard.list(ddl.getIndexes())){
                    String kind=Objects.toString(idx.getType(),"").toUpperCase(Locale.ROOT);
                    if(!Set.of("PRIMARY KEY","KEY","INDEX","UNIQUE","UNIQUE KEY","UNIQUE INDEX").contains(kind)||idx.getUsing()!=null||!SelectGuard.list(idx.getIndexSpec()).isEmpty())
                        return "DDL_SHAPE_NOT_PROJECTED";
                    String key=kind.equals("PRIMARY KEY")?"PRIMARY":idx.getName();if(key==null||!key.matches("(?i)"+ID))return "DDL_SHAPE_NOT_PROJECTED";
                    var columns=SelectGuard.list(idx.getColumns()).stream().map(part->part.getColumnName()+" "+String.join(" ",SelectGuard.list(part.getParams()))).toList();
                    if(!table.key(bare(key),columns))return "KEY_DEFINITION_NOT_CONFIRMED";
                }
                tables.put(name,table);return null;
            }
            var k=IndexNameHistory.change(sql);
            if(k!=null){
                var t=tables.get(k.table());if(t==null)return "TABLE_NOT_DECLARED";
                switch(k.op()){
                    case ADD->{if(t.keys.containsKey(k.index()))return "INDEX_NAME_ALREADY_DECLARED";if(!t.key(k.index(),Arrays.asList(k.parts().substring(1,k.parts().length()-1).split(",",-1))))return "KEY_DEFINITION_NOT_CONFIRMED";}
                    case DROP->{if(t.keys.remove(k.index())==null)return "DROP_TARGET_NOT_DECLARED";}
                    case RENAME->{var old=t.keys.get(k.old());if(old==null||t.keys.containsKey(k.index()))return "KEY_RENAME_NOT_CONFIRMED";t.keys.remove(k.old());t.keys.put(k.index(),old);}
                }
                return null;
            }
            var dropped=IndexNameHistory.droppedTable(sql);
            if(dropped!=null)return tables.remove(dropped)==null?"TABLE_NOT_DECLARED":null;
            var tableRename=IndexNameHistory.tableRename(sql);
            if(tableRename!=null){
                String src=tableRename.source(),dest=tableRename.destination();var t=tables.get(src);if(t==null)return "TABLE_NOT_DECLARED";
                if(tables.keySet().stream().anyMatch(dest::equalsIgnoreCase))return "TABLE_RENAME_NOT_CONFIRMED";
                tables.remove(src);tables.put(dest,t);return null;
            }
            var rename=RENAME_COLUMN.matcher(sql);
            if(rename.matches()){
                String src=bare(rename.group(1)),dest=bare(rename.group(3));var t=tables.get(src);if(t==null)return "TABLE_NOT_DECLARED";
                String old=bare(rename.group(2));
                if(!t.types.containsKey(old)||t.types.containsKey(dest))return "COLUMN_RENAME_NOT_CONFIRMED";
                t.types.put(dest,t.types.remove(old));t.widths.put(dest,t.widths.remove(old));
                if(t.domains.containsKey(old))t.domains.put(dest,t.domains.remove(old));if(t.nullable.remove(old))t.nullable.add(dest);
                t.keys.replaceAll((indexName,parts)->parts.stream().map(p->p.name().equalsIgnoreCase(old)?new MetadataReader.KeyPart(dest,p.prefix(),p.direction()):p).toList());
                return null;
            }
            var m=ALTER_COL.matcher(sql);if(!m.matches())return "DDL_SHAPE_NOT_PROJECTED";
            var t=tables.get(bare(m.group(1)));if(t==null)return "TABLE_NOT_DECLARED";
            String value=m.group(3);
            if(m.group(2).equalsIgnoreCase("DROP")){
                if(!value.matches("(?i)"+ID))return "DDL_SHAPE_NOT_PROJECTED";
                String col=bare(value);if(!t.types.containsKey(col))return "DROP_TARGET_NOT_DECLARED";if(t.types.size()==1)return "CANNOT_DROP_LAST_COLUMN";
                // No FKs/functional indexes enter this model. MySQL removes the part,
                // and removes the key if it contained only the dropped column.
                t.keys.replaceAll((indexName,parts)->parts.stream().filter(p->!p.name().equalsIgnoreCase(col)).toList());
                t.keys.values().removeIf(List::isEmpty);
                t.types.remove(col);t.nullable.remove(col);t.widths.remove(col);t.domains.remove(col);return null;
            }
            return t.definition(value,m.group(2).equalsIgnoreCase("MODIFY"));
        }
        MetadataReader metadata(){
            var types=new HashMap<String,Map<String,String>>();var keys=new HashMap<String,List<List<MetadataReader.KeyPart>>>();
            var nulls=new HashMap<String,Set<String>>();var widths=new HashMap<String,Map<String,IndexWidth>>();
            var domains=new HashMap<String,Map<String,MetadataReader.TextDomain>>();
            tables.forEach((name,t)->{
                types.put(name,t.types);keys.put(name,List.copyOf(t.keys.values()));nulls.put(name,t.nullable);
                widths.put(name,t.widths);domains.put(name,t.domains);
            });
            return new MetadataReader(types,keys,List.of(),nulls,widths,Map.of(),domains,Map.of(),Map.of());
        }
    }
}
