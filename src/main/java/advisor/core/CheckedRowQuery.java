package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;

/** Separate execution gate for deterministic unordered row projections, not the offline review grammar. */
public final class CheckedRowQuery {
    private final String table;
    private final Set<String> refs;
    private final String dateColumn;
    CheckedRowQuery(String t,Set<String> refs,String dateColumn){
        table=t;this.refs=Set.copyOf(refs);this.dateColumn=dateColumn;
    }
    public String dateColumn(){return dateColumn;}
    public String table(){return table;}
    public static CheckedRowQuery parse(String sql){return parse(sql,false);}
    public static CheckedRowQuery parseAutomatic(String sql){return parse(sql,true);}
    private static CheckedRowQuery parse(String sql,boolean automatic){
        if(sql==null||sql.length()>10000)throw SelectGuard.unsupported();
        var tokens=SelectGuard.tokens(sql);if(tokens.size()>512)throw SelectGuard.unsupported();
        var q=SelectGuard.parseOnline(sql).ast();
        if(!(q.getFromItem() instanceof Table t)||t.getSchemaName()!=null||t.getAlias()!=null
            ||!SelectGuard.list(q.getJoins()).isEmpty()||q.getSelectItems().size()>8)throw SelectGuard.unsupported();
        String name=SelectGuard.id(t.getName());var refs=new HashSet<String>();var cols=new StringJoiner(",");
        for(var i:q.getSelectItems()){
            if(!(i.getExpression() instanceof Column c))throw SelectGuard.unsupported();
            check(c,name,refs);var alias=i.getAlias();
            cols.add(c.toString()+(alias==null?"":(alias.isUseAs()?" AS ":" ")+SelectGuard.id(alias.getName())));
        }
        String allowed="SELECT "+cols+" FROM "+name;
        var dates=new ArrayList<String>();
        if(q.getWhere()!=null){
            if(automatic)checkAuto(q.getWhere(),name,refs,dates);
            else check(q.getWhere(),name,refs);
            allowed+=" WHERE "+(automatic?SelectGuard.checkedWhere(q.getWhere()):SelectGuard.expr(q.getWhere()));
        }
        if(!tokens.isEmpty()&&tokens.getLast().equals(";"))tokens.removeLast();
        if(!tokens.equals(SelectGuard.tokens(allowed)))throw SelectGuard.unsupported();
        return new CheckedRowQuery(name,refs,dates.isEmpty()?null:dates.getFirst());
    }
    // Only descend through AND, never through a disjunction, subquery or arbitrary function.
    private static void checkAuto(Expression e,String table,Set<String> refs,List<String> dates){
        if(e instanceof AndExpression a){
            checkAuto(a.getLeftExpression(),table,refs,dates);
            checkAuto(a.getRightExpression(),table,refs,dates);
        }else if(e instanceof ParenthesedExpressionList<?> p && p.size()==1){
            checkAuto(p.getFirst(),table,refs,dates);
        }else if(e instanceof EqualsTo eq && eq.getLeftExpression() instanceof Function f
                && "DATE".equalsIgnoreCase(f.getName()) && f.getParameters()!=null && f.getParameters().size()==1
                && f.getParameters().getFirst() instanceof Column c && eq.getRightExpression() instanceof StringValue value){
            if(!dates.isEmpty() || !value.getValue().matches("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}"))
                throw SelectGuard.unsupported();
            try{
                if(java.time.LocalDate.parse(value.getValue()).plusDays(1).getYear()>9999)throw SelectGuard.unsupported();
            }catch(java.time.DateTimeException invalid){throw SelectGuard.unsupported();}
            check(c,table,refs);
            dates.add(c.getColumnName());
        }else check(e,table,refs);
    }
    private static void check(Expression e,String table,Set<String> refs){
        if(e instanceof Column c){
            if(c.getTable()!=null&&!table.equals(c.getTable().getFullyQualifiedName()))throw SelectGuard.unsupported();
            refs.add(SelectGuard.id(c.getColumnName()));return;
        }
        if(e instanceof LongValue||e instanceof NullValue||e instanceof StringValue)return;
        if(e instanceof ParenthesedExpressionList<?> p&&p.size()==1){check(p.getFirst(),table,refs);return;}
        if(e instanceof InExpression in&&in.getLeftExpression() instanceof Column col&&in.getRightExpression() instanceof ParenthesedExpressionList<?> list
                &&list.size()<=128&&list.stream().allMatch(x->x instanceof LongValue||x instanceof StringValue||x instanceof NullValue)){
            check(col,table,refs);return;
        }
        if(e instanceof IsNullExpression n&&n.getLeftExpression() instanceof Column col){check(col,table,refs);return;}
        if(e instanceof EqualsTo||e instanceof NotEqualsTo||e instanceof GreaterThan||e instanceof GreaterThanEquals||
                e instanceof MinorThan||e instanceof MinorThanEquals||e instanceof OrExpression||e instanceof AndExpression){
            var b=(BinaryExpression)e;check(b.getLeftExpression(),table,refs);check(b.getRightExpression(),table,refs);return;
        }
        throw SelectGuard.unsupported();
    }
    /** Call inside an owned read-only transaction. Pin the object, then re-prove identity and widths. */
    public boolean confirm(Connection c)throws SQLException{
        var ddl=MetadataReader.persistentDefinition(c,new String[]{table});
        if(ddl.isEmpty()||!definition(ddl.get()))return false;
        try(var s=c.createStatement();var r=s.executeQuery("SELECT 1 FROM "+VisibleColumns.quote(table)+" LIMIT 0")){
            if(r.next())return false;
        }
        return ddl.equals(MetadataReader.persistentDefinition(c,new String[]{table}));
    }
    boolean definition(String ddl){return definition(ddl,null);}
    boolean definition(String ddl,String exactTextKey){
        try{
            if(!ddl.startsWith("CREATE TABLE ")||ddl.contains("/*!")||!(OfflineInput.mutation(ddl) instanceof CreateTable d)||!TableUniqueness.innodb(d)
                    ||!TableUniqueness.unquote(d.getTable().getName()).equals(table))return false;
            var safe=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for(var col:SelectGuard.list(d.getColumnDefinitions())){
                var specs=SelectGuard.list(col.getColumnSpecs());if(specs.stream().anyMatch(x->"GENERATED".equalsIgnoreCase(x)||"AS".equalsIgnoreCase(x)))return false;
                String type=col.getColDataType().toString().toUpperCase(Locale.ROOT).replace(" ","");
                // SHOW CREATE can include the charset in the type itself. Only groupFilter
                // proves the corresponding column collation from dictionary metadata.
                if(exactTextKey!=null && exactTextKey.equals(TableUniqueness.unquote(col.getColumnName())))
                    type=type.replaceFirst("CHARACTERSETUTF8MB4$","");
                if(dateColumn!=null && dateColumn.equalsIgnoreCase(TableUniqueness.unquote(col.getColumnName()))
                        && !type.startsWith("DATETIME"))return false;
                if(type.matches("(?:TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT)(?:\\([0-9]{1,2}\\))?(?:UNSIGNED)?|DATE|DATETIME(?:\\([0-6]\\))?|TIMESTAMP(?:\\([0-6]\\))?|(?:VAR)?CHAR\\((?:[1-9]|[1-5][0-9]|6[0-4])\\)"))
                    safe.add(TableUniqueness.unquote(col.getColumnName()));
            }
            return safe.containsAll(refs);
        }catch(IllegalArgumentException noProof){return false;}
    }
}
