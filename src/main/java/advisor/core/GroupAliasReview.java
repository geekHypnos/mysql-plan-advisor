package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.arithmetic.*;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.select.*;

/** A projection name alone cannot prove what MySQL groups by: local inputs win. */
final class GroupAliasReview {
    private record Use(Column key,SelectItem<?> definition,List<Column> operands){}
    static String scalar(Expression e,List<Column> operands){
        if(e instanceof Column c){operands.add(c);return SelectGuard.expr(c);}
        if(e instanceof LongValue || e instanceof StringValue)return SelectGuard.expr(e);
        if(e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression inner){
            var child=scalar(inner,operands);return child==null?null:"("+child+")";
        }
        if(e instanceof Addition || e instanceof Subtraction || e instanceof Multiplication || e instanceof Division || e instanceof Modulo){
            var b=(BinaryExpression)e;String l=scalar(b.getLeftExpression(),operands),r=scalar(b.getRightExpression(),operands);
            return l==null || r==null?null:l+" "+b.getStringExpression()+" "+r;
        }
        if(e instanceof Function f && f.getParameters()!=null){
            var name=f.getName().toUpperCase(Locale.ROOT);
            int arity=switch(name){case "MOD" -> 2;case "YEAR","MONTH","DATE","LOWER","UPPER","FROM_UNIXTIME" -> 1;default -> -1;};
            if(f.getParameters().size()!=arity)return null;
            var args=new StringJoiner(",");for(var arg:f.getParameters()){
                String s=scalar(arg,operands);if(s==null)return null;args.add(s);
            }
            return name+"("+args+")";
        }
        return null;
    }
    static List<Finding> review(ParsedQuery q,java.util.function.Function<String,String> definition){
        var p=q.ast();
        if(p.getGroupBy()==null || p.getGroupBy().getGroupByExpressionList()==null)return List.of();
        var uses=new ArrayList<Use>();
        for(var key:p.getGroupBy().getGroupByExpressionList())if(key instanceof Column c){
            // SHOW CREATE can hide MySQL's generated invisible PK of this name.
            if("my_row_id".equalsIgnoreCase(c.getColumnName()))continue;
            var item=OfflineReview.computedProjection(p,c);
            if(item==null)continue;
            var operands=new ArrayList<Column>();String s=scalar(item.getExpression(),operands);
            if(s!=null && !operands.isEmpty() && operands.stream().noneMatch(col->"my_row_id".equalsIgnoreCase(col.getColumnName())))uses.add(new Use(c,item,operands));
        }
        if(uses.isEmpty())return List.of();
        var sources=new ArrayList<FromItem>();sources.add(p.getFromItem());
        for(var j:SelectGuard.list(p.getJoins()))sources.add(j.getRightItem());
        var tables=new LinkedHashSet<String>();var owners=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for(var source:sources){
            if(!(source instanceof Table t) || !owners.add(QueryScope.visibleName(t)))return List.of();
            tables.add(t.getFullyQualifiedName());
        }
        var schema=new HashMap<String,Set<String>>();
        for(String table:tables){
            var names=columns(definition.apply(table));
            if(names.isEmpty())return List.of();
            schema.put(table,names);
        }
        var bindings=ColumnResolver.resolve(q,schema).bindings();
        var out=new ArrayList<Finding>();
        for(var u:uses){
            if(!hasStatus(bindings,u.key,QueryFacts.Status.PROJECTION) || !u.operands.stream().allMatch(c->
                hasStatus(bindings,c,QueryFacts.Status.BOUND) || hasStatus(bindings,c,QueryFacts.Status.MERGED)))continue;
            out.add(new Finding("CLA.010",Finding.Severity.INFO,"分组键解析为本查询块的计算投影，而不是同名输入列。",
                    List.of(OfflineInput.fragment(q.sql(),u.key),OfflineInput.fragment(q.sql(),u.definition)),
                    "结合执行计划检查分组开销；该诊断不证明使用了临时表或发生排序。"));
        }
        return List.copyOf(out);
    }
    private static boolean hasStatus(Map<Column,QueryFacts.Ref> refs,Column c,QueryFacts.Status status){
        var r=refs.get(c);return r!=null && r.status()==status;
    }
    private static Set<String> columns(String ddl){
        if(ddl==null)return Set.of();
        // This version marker changes visibility, not the declared column name.
        // Do not use a partial parse of any other version-dependent definition as proof of absence.
        if(ddl.replace("/*!80023 INVISIBLE */","").contains("/*!"))return Set.of();
        try{
            if(!(OfflineInput.single(ddl) instanceof CreateTable t) || t.getSelect()!=null)return Set.of();
            var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for(var col:SelectGuard.list(t.getColumnDefinitions()))
                if(!names.add(SelectGuard.id(TableUniqueness.unquote(col.getColumnName()))))return Set.of();
            return names;
        }catch(IllegalArgumentException unavailable){return Set.of();}
    }
}
