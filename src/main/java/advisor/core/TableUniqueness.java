package advisor.core;

import java.util.*;
import net.sf.jsqlparser.statement.create.table.ColumnDefinition;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** What a canonical SHOW CREATE TABLE actually proves, not a guess from index names. */
final class TableUniqueness {
    record Key(boolean primary,List<String> columns){}
    private static final Set<String> UNIQUE=Set.of("PRIMARY KEY","UNIQUE","UNIQUE INDEX","UNIQUE KEY");
    static boolean innodb(CreateTable ddl){
        // SHOW CREATE on MySQL emits ENGINE first. A MERGE table, for example,
        // does not enforce uniqueness globally across its underlying tables.
        var options=SelectGuard.list(ddl.getTableOptionsStrings());
        return options.size()>=3 && "ENGINE".equalsIgnoreCase(options.get(0)) && "=".equals(options.get(1))
                && "InnoDB".equalsIgnoreCase(options.get(2));
    }
    static List<Key> keys(CreateTable ddl){
        if(!innodb(ddl))return List.of();
        var keys=new ArrayList<Key>();
        for(var idx:SelectGuard.list(ddl.getIndexes())){
            String kind=idx.getType();
            if(kind==null || !UNIQUE.contains(kind.toUpperCase(Locale.ROOT)))continue;
            var parts=SelectGuard.list(idx.getColumns());
            if(parts.isEmpty())continue;
            var names=new ArrayList<String>();
            for(var part:parts){
                String name=unquote(part.getColumnName());
                var params=SelectGuard.list(part.getParams());
                if(!name.matches("[A-Za-z_][A-Za-z_0-9]*") || !(params.isEmpty() ||
                        params.size()==1 && Set.of("ASC","DESC").contains(params.getFirst().toUpperCase(Locale.ROOT))))break;
                names.add(name);
            }
            if(names.size()==parts.size())keys.add(new Key("PRIMARY KEY".equalsIgnoreCase(kind),List.copyOf(names)));
        }
        return keys;
    }
    static boolean integer(CreateTable ddl,String name,boolean requireNotNull){
        for(ColumnDefinition col:SelectGuard.list(ddl.getColumnDefinitions())){
            if(!unquote(col.getColumnName()).equalsIgnoreCase(name) || col.getColDataType()==null ||
                    !col.getColDataType().getDataType().matches("(?i)(TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT)( UNSIGNED)?"))continue;
            // Only consume the leading DDL declaration, not a comment, CHECK, or generation expression.
            var specs=SelectGuard.list(col.getColumnSpecs());
            return !requireNotNull || specs.size()>=2 && "NOT".equalsIgnoreCase(specs.get(0)) && "NULL".equalsIgnoreCase(specs.get(1));
        }
        return false;
    }
    static String integerDomain(CreateTable ddl,String name){
        if(!integer(ddl,name,false))return null;
        for(var c:ddl.getColumnDefinitions()){
            if(!unquote(c.getColumnName()).equalsIgnoreCase(name))continue;
            String type=c.getColDataType().getDataType().toUpperCase(Locale.ROOT).replace("INTEGER","INT");
            var specs=SelectGuard.list(c.getColumnSpecs());
            boolean unsigned=type.endsWith(" UNSIGNED") || !specs.isEmpty() && specs.getFirst().equalsIgnoreCase("UNSIGNED");
            return type.replace(" UNSIGNED","")+(unsigned?" UNSIGNED":"");
        }
        return null;
    }
    static boolean fits(CreateTable table,String name,net.sf.jsqlparser.expression.Expression literal){
        var domain=integerDomain(table,name);
        return ConstantFilter.integer(literal).filter(n->fits(domain,n)).isPresent();
    }
    static boolean fits(String domain,java.math.BigInteger value){
        if(domain==null || value.signum()<0)return false;
        int bits=switch(domain.replace(" UNSIGNED","")){
            case "TINYINT" -> 8;
            case "SMALLINT" -> 16;
            case "MEDIUMINT" -> 24;
            case "INT" -> 32;
            case "BIGINT" -> 64;
            default -> -1;
        };
        return value.bitLength()<=(domain.endsWith(" UNSIGNED")?bits:bits-1);
    }
    /** Equality for membership regrouping must have the same equivalence classes
     * as the join predicate. Never infer this for collated text, floating point or timestamps. */
    record MembershipDomain(String family,boolean notNull){}
    private static final java.util.regex.Pattern SHORT_BYTES=java.util.regex.Pattern.compile("(?:VAR)?BINARY\\(([1-9][0-9]{0,2})\\)");
    static MembershipDomain membershipDomain(CreateTable ddl,String name){
        for(var col:SelectGuard.list(ddl.getColumnDefinitions())){
            if(!unquote(col.getColumnName()).equalsIgnoreCase(name) || col.getColDataType()==null)continue;
            if(integer(ddl,name,false))return new MembershipDomain("INTEGER",integer(ddl,name,true));
            String type=col.getColDataType().toString().toUpperCase(Locale.ROOT).replace(" ","");
            // The complete type (including padding kind and width) is the domain key.
            // Do not treat CHAR/VARCHAR ... BINARY as binary-string storage.
            var bytes=SHORT_BYTES.matcher(type);
            boolean shortBytes=bytes.matches() && Integer.parseInt(bytes.group(1))<=255;
            if(!shortBytes && !type.matches("DATE|DATETIME(\\([0-6]\\))?|(DECIMAL|NUMERIC)\\([0-9]{1,2},[0-9]{1,2}\\)"))return null;
            var specs=SelectGuard.list(col.getColumnSpecs());
            boolean notNull=specs.size()>=2 && "NOT".equalsIgnoreCase(specs.get(0)) && "NULL".equalsIgnoreCase(specs.get(1));
            return new MembershipDomain(type,notNull);
        }
        return null;
    }
    static String unquote(String name){
        return name!=null && name.length()>=2 && name.startsWith("`") && name.endsWith("`")?name.substring(1,name.length()-1):Objects.toString(name,"");
    }
}
