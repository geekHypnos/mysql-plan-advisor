package advisor.core;

import java.sql.Connection;
import java.util.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.update.Update;

/** Native checks SET targets; the fixed callback also inspects SET reads. Neither executes the UPDATE. */
final class UpdateKeyReview {
    private record Target(Column column,Table qualifiedOwner,boolean read){}
    private record Definition(Set<String> columns,Set<String> primary){}

    static List<Finding> inspect(Connection c,String sql){return prepare(sql,false,false).inspect(c);}
    static MysqlAdvisor.PreparedMetadataAudit prepare(String sql,boolean localOnly,boolean fixedOperands){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+") || !(OfflineInput.single(sql) instanceof Update u)
                || u.getTable()==null || u.getFromItem()!=null || !SelectGuard.list(u.getJoins()).isEmpty()
                || !SelectGuard.list(u.getWithItemsList()).isEmpty() || u.getReturningClause()!=null)
            throw unsupported();
        var parser=CCJSqlParserUtil.newParser(sql);
        for(var t=parser.getNextToken();t.kind!=0;t=parser.getNextToken())
            if("?".equals(t.image))throw new UnboundParameterException();
        var tables=new ArrayList<Table>();
        tables.add(bindingTable(u.getTable()));
        for(var j:SelectGuard.list(u.getStartJoins())){
            if(!(j.getRightItem() instanceof Table t) || u.getLimit()!=null || !SelectGuard.list(u.getOrderByElements()).isEmpty())
                throw unsupported();
            tables.add(bindingTable(t));
        }
        if(localOnly && new net.sf.jsqlparser.util.TablesNamesFinder<Void>().getTables(u).stream().anyMatch(t->t.contains(".")))throw unsupported();
        StarExpansion.checkNames(tables);
        var targets=new ArrayList<Target>();
        for(var set:u.getUpdateSets())for(var col:set.getColumns())targets.add(target(col,tables,false));
        if(fixedOperands){
            var reads=new net.sf.jsqlparser.expression.ExpressionVisitorAdapter<Void>(){
                @Override public <S> Void visit(Column c,S context){targets.add(target(c,tables,true));return null;}
                @Override public <S> Void visit(net.sf.jsqlparser.statement.select.Select sub,S context){throw unsupported();}
                @Override public <S> Void visit(net.sf.jsqlparser.statement.select.ParenthesedSelect sub,S context){
                    throw unsupported(); // its names do not belong to the outer SET scope
                }
            };
            for(var set:u.getUpdateSets())for(var expr:set.getValues())expr.accept(reads,null);
        }
        if(targets.isEmpty())throw unsupported();

        // A self-join shares a definition, not a table instance. Unqualified targets must
        // resolve on exactly one instance; merged USING/NATURAL names are not writable proof.
        return c->boundTargets(c,sql,tables,targets);
    }
    // Bind on decoded identifier components, never on an optionally quoted SQL
    // fragment. Keep the original Column for exact source locations.
    private static Target target(Column col,List<Table> tables,boolean read){
        identifier(col.getColumnName());
        var owner=col.getTable()!=null?StarExpansion.bind(bindingTable(col.getTable()),tables):tables.size()==1?tables.getFirst():null;
        return new Target(col,owner,read);
    }
    private static String identifier(String spelling){
        return SelectGuard.id(TableUniqueness.unquote(spelling));
    }
    private static Table bindingTable(Table original){
        if(original.getNameParts().isEmpty() || original.getNameParts().size()>2)throw unsupported();
        String name=identifier(original.getName());
        var t=original.getSchemaName()==null?new Table(name):new Table(identifier(original.getSchemaName()),name);
        if(original.getAlias()!=null)t.setAlias(new net.sf.jsqlparser.expression.Alias(identifier(original.getAlias().getName())));
        return t;
    }
    private static List<Finding> boundTargets(Connection c,String sql,List<Table> tables,List<Target> targets){
        var definitions=new HashMap<String,Definition>();
        var hits=new ArrayList<Finding>();
        for(var target:targets){
            String name=identifier(target.column().getColumnName());
            Definition match=null;
            for(var t:target.qualifiedOwner()==null?tables:List.of(target.qualifiedOwner())){
                var def=definitions.computeIfAbsent(t.getFullyQualifiedName(),k->definition(c,k));
                if(!def.columns().contains(name))continue;
                if(match!=null)throw unsupported();
                match=def;
            }
            if(match==null)throw unsupported();
            if(match.primary().contains(name) && target.read()){
                var e=OfflineInput.fragment(sql,target.column());
                hits.add(new Finding("CLA.016",Finding.Severity.INFO,"SET 表达式读取了主键。",
                        List.of(Evidence.sql(e.span(),"primary_key_read_in_set",e.value(),"sql")),
                        "固定规则也检查 SET 右侧：该位置仅读取主键，不表示修改了键值。"));
            }else if(match.primary().contains(name))hits.add(new Finding("CLA.016",Finding.Severity.WARNING,"UPDATE 给主键列赋值。",
                    List.of(OfflineInput.fragment(sql,target.column())),"确认键值变更是否必要，并检查重复键、外键与锁定影响。"));
        }
        return List.copyOf(hits);
    }
    private static Definition definition(Connection c,String table){
        var ddl=MetadataReader.persistentDefinition(c,table.split("\\.")).orElseThrow(UpdateKeyReview::unsupported);
        if(ddl.contains("/*!") || !(OfflineInput.mutation(ddl) instanceof CreateTable def)
                || SelectGuard.list(def.getColumnDefinitions()).isEmpty())throw unsupported();
        var keys=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for(var idx:SelectGuard.list(def.getIndexes()))if("PRIMARY KEY".equalsIgnoreCase(idx.getType())){
            if(SelectGuard.list(idx.getColumnsNames()).isEmpty())throw unsupported();
            for(var col:idx.getColumnsNames())keys.add(TableUniqueness.unquote(col));
        }
        var columns=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for(var col:def.getColumnDefinitions()){
            String name=TableUniqueness.unquote(col.getColumnName());
            if(!columns.add(name))throw unsupported();
            var specs=SelectGuard.list(col.getColumnSpecs()).stream().map(v->v.toUpperCase(Locale.ROOT)).toList();
            if(Collections.indexOfSubList(specs,List.of("PRIMARY","KEY"))>=0)keys.add(name);
        }
        if(!columns.containsAll(keys))throw unsupported();
        return new Definition(columns,keys);
    }
    private static IllegalArgumentException unsupported(){
        return new IllegalArgumentException("无法用当前会话的持久基础表定义唯一绑定 UPDATE 赋值目标。");
    }
}
