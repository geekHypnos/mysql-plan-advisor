package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.select.*;
import static advisor.core.SelectGuard.*;

/** Opt-in families. Source tokens must match the guard rendering before any connection is opened. */
public final class AutomaticShape {
    public enum Kind { rows,group,join,semi,page }
    private final ParsedQuery query;
    private final Kind kind;
    private final Map<String,Set<String>> refs=new LinkedHashMap<>();
    private final Table left;
    private Table right,dateOwner;
    private String key,innerKey,date,count;
    private boolean year;
    private final List<String> projection=new ArrayList<>();
    private String generated,rule,requirement;
    private AutomaticShape(Kind kind,ParsedQuery query){
        this.kind=kind;this.query=query;
        var q=query.ast();
        left=table(q,kind==Kind.join||kind==Kind.semi);
        require(q.getSelectItems().size()<=8 && q.getOffset()==null);
        if(kind!=Kind.group)require(q.getGroupBy()==null && q.getHaving()==null);
        if(kind!=Kind.join)require(list(q.getJoins()).isEmpty());
        if(kind!=Kind.page)require(q.getLimit()==null && q.getOrderByElements()==null);
        switch(kind){
            case group -> group(q);
            case join -> join(q);
            case semi -> semi(q);
            case page -> page(q);
            default -> throw unsupported();
        }
    }
    static AutomaticShape parse(Kind kind,String sql){
        require(sql!=null && sql.length()<=10000 && tokens(sql).size()<=512);
        return new AutomaticShape(kind,parseAutomaticSource(sql));
    }
    ParsedQuery query(){return query;}
    public String table(){return left.getName();}
    public String dateTable(){return dateOwner==null?null:dateOwner.getName();}
    public String dateColumn(){return date;}
    public boolean ordered(){return kind==Kind.page;}
    private static void require(boolean ok){if(!ok)throw unsupported();}
    private Table table(PlainSelect p,boolean alias){
        require(p.getFromItem() instanceof Table);
        return register((Table)p.getFromItem(),alias);
    }
    private Table register(Table t,boolean alias){
        require(t.getSchemaName()==null && (t.getAlias()!=null)==alias);
        require(refs.keySet().stream().noneMatch(n->n.equalsIgnoreCase(t.getName())));
        refs.put(id(t.getName()),new HashSet<>());
        if(alias)require(!id(t.getAlias().getName()).equalsIgnoreCase("mpa_keys"));
        return t;
    }
    private static String alias(Table t){return t.getAlias()==null?null:t.getAlias().getName();}
    private String column(Object value,Table owner){
        require(value instanceof Column);
        Column c=(Column)value;
        String qualifier=c.getTable()==null?null:c.getTable().getFullyQualifiedName();
        require(Objects.equals(alias(owner),qualifier));
        String name=id(c.getColumnName());refs.get(owner.getName()).add(name);
        return name;
    }
    private void project(PlainSelect q,boolean both){
        for(var item:q.getSelectItems()){
            require(item.getAlias()==null && item.getExpression() instanceof Column);
            var c=(Column)item.getExpression();
            boolean other=both && c.getTable()!=null && alias(right).equals(c.getTable().getName());
            column(c,other?right:left);projection.add(expr(c));
        }
    }
    private void dateFilter(PlainSelect q){
        require(q.getWhere() instanceof EqualsTo);
        var e=(EqualsTo)q.getWhere();
        require(e.getLeftExpression() instanceof Function);
        var f=(Function)e.getLeftExpression();
        year="YEAR".equalsIgnoreCase(f.getName());
        require(year?kind==Kind.group && e.getRightExpression() instanceof LongValue:
                "DATE".equalsIgnoreCase(f.getName()) && e.getRightExpression() instanceof StringValue);
        require(f.getParameters()!=null && f.getParameters().size()==1);
        dateOwner=left;
        date=column(f.getParameters().getFirst(),dateOwner);
    }
    private void group(PlainSelect q){
        require(q.getSelectItems().size()==2 && q.getGroupBy()!=null && q.getSelectItem(0).getAlias()==null);
        key=column(q.getSelectItem(0).getExpression(),left);
        var keys=q.getGroupBy().getGroupByExpressionList();
        require(keys!=null && keys.size()==1 && key.equalsIgnoreCase(column(keys.getFirst(),left)));
        var aggregate=q.getSelectItem(1);
        require(aggregate.getExpression() instanceof Function);
        var f=(Function)aggregate.getExpression();
        require("COUNT".equalsIgnoreCase(f.getName()));
        var a=aggregate.getAlias();
        require(a==null || !key.equalsIgnoreCase(a.getName()));
        String select="SELECT "+key+", COUNT(*)"+(a==null?"":" AS "+id(a.getName()))+" FROM "+table();
        if(f.getParameters()!=null && f.getParameters().getFirst() instanceof Column col){
            require(a!=null && q.getWhere()==null && q.getHaving()==null);
            count=column(col,left);
            generate("COUNT_NOT_NULL",select+" GROUP BY "+key,"直接非空整数列，显式保留聚合标签");
        }else if(q.getHaving()!=null){
            require(q.getWhere()==null && q.getHaving() instanceof EqualsTo);
            var e=(EqualsTo)q.getHaving();
            require(key.equalsIgnoreCase(column(e.getLeftExpression(),left)) && e.getRightExpression() instanceof LongValue);
            generate("GROUP_KEY_HAVING",select+" WHERE "+expr(e)+" GROUP BY "+key,"直接整数分组键，不引用聚合别名");
        }else dateFilter(q);
    }
    private void join(PlainSelect q){
        require(list(q.getJoins()).size()==1);
        var j=q.getJoins().getFirst();
        require(j.isInner() && !j.isNatural() && !j.isLeft() && !j.isRight() && !j.isOuter() && !j.isCross()
                && j.getRightItem() instanceof Table && list(j.getUsingColumns()).isEmpty() && j.getOnExpressions().size()==1);
        right=register((Table)j.getRightItem(),true);
        require(!alias(left).equalsIgnoreCase(alias(right)));
        var on=j.getOnExpressions().iterator().next();
        require(on instanceof EqualsTo);
        key=column(((EqualsTo)on).getLeftExpression(),left);
        innerKey=column(((EqualsTo)on).getRightExpression(),right);
        project(q,true);dateFilter(q);
    }
    private void semi(PlainSelect q){
        project(q,false);
        require(q.getWhere() instanceof InExpression);
        var in=(InExpression)q.getWhere();
        require(!in.isNot() && in.getRightExpression() instanceof ParenthesedSelect);
        key=column(in.getLeftExpression(),left);
        var nested=((ParenthesedSelect)in.getRightExpression()).getSelect();
        require(nested instanceof PlainSelect);
        var sub=(PlainSelect)nested;
        right=table(sub,true);
        require(!alias(left).equalsIgnoreCase(alias(right)) && sub.getSelectItems().size()==1 && sub.getSelectItem(0).getAlias()==null &&
                sub.getWhere()==null && sub.getGroupBy()==null && sub.getHaving()==null && sub.getLimit()==null &&
                sub.getOrderByElements()==null && list(sub.getJoins()).isEmpty());
        innerKey=column(sub.getSelectItem(0).getExpression(),right);
        String k=alias(right)+"."+innerKey;
        generate("POSITIVE_IN_SEMIJOIN","SELECT "+String.join(", ",projection)+" FROM "+table()+" "+alias(left)+
                " INNER JOIN (SELECT "+k+" FROM "+right.getName()+" "+alias(right)+" GROUP BY "+k+
                ") mpa_keys ON "+alias(left)+"."+key+" = mpa_keys."+innerKey,"两侧整数域，内键去重；NULL 等值不命中");
    }
    private void page(PlainSelect q){
        project(q,false);
        require(q.getWhere()==null && list(q.getOrderByElements()).size()==1 && q.getLimit()!=null);
        var order=q.getOrderByElements().getFirst();
        key=column(order.getExpression(),left);
        var limit=q.getLimit();
        require(limit.getOffset() instanceof LongValue && limit.getRowCount() instanceof LongValue);
        long offset=((LongValue)limit.getOffset()).getValue(),size=((LongValue)limit.getRowCount()).getValue();
        require(offset>=1000 && offset<=10000000 && size>=1 && size<=10000);
        String sort=key+(order.isAsc()?" ASC":" DESC");
        String cols=String.join(", ",projection.stream().map(c->"mpa_row."+c).toList());
        generate("DEFERRED_PAGE_JOIN","SELECT "+cols+" FROM "+table()+" mpa_row INNER JOIN (SELECT "+key+" FROM "+table()+
                " ORDER BY "+sort+" LIMIT "+offset+", "+size+") mpa_keys ON mpa_row."+key+" = mpa_keys."+key+
                " ORDER BY mpa_row."+sort,"非空单列整数唯一全序；保持页内顺序。游标分页需客户端提供上页键。");
    }
    private void generate(String code,String sql,String reason){
        rule=code;requirement=reason;
        // Only fixed builders above may generate a target. Reject even a valid-looking new physical table.
        require(parseForAnalysis(sql).physicalTables().equals(query.physicalTables()));
        generated=sql;
    }
    boolean proven(Map<String,String> ddl){
        var tables=new HashMap<String,CreateTable>();
        for(var entry:refs.entrySet()){
            String name=entry.getKey(),text=ddl.get(name);
            if(text==null || !new CheckedRowQuery(name,entry.getValue(),null).definition(text))return false;
            tables.put(name,(CreateTable)OfflineInput.mutation(text));
        }
        var main=tables.get(table());
        if(!TableUniqueness.integer(main,key,ordered()))return false;
        if(right!=null && !TableUniqueness.integer(tables.get(right.getName()),innerKey,false))return false;
        if(count!=null && !TableUniqueness.integer(main,count,true))return false;
        if(date!=null){
            var domain=TableUniqueness.membershipDomain(tables.get(dateTable()),date);
            if(domain==null || !(domain.family().startsWith("DATETIME") || year && domain.family().equals("DATE")))return false;
        }
        return !ordered() || TableUniqueness.keys(main).stream().anyMatch(k->k.columns().size()==1 && key.equalsIgnoreCase(k.columns().getFirst()));
    }
    public boolean confirm(Connection c)throws SQLException{
        var ddl=new LinkedHashMap<String,String>();
        for(String name:refs.keySet()){
            var text=MetadataReader.persistentDefinition(c,new String[]{name});
            if(text.isEmpty())return false;
            ddl.put(name,text.get());
        }
        if(!proven(ddl))return false;
        for(String name:refs.keySet()){
            try(var s=c.createStatement();var r=s.executeQuery("SELECT 1 FROM "+VisibleColumns.quote(name)+" LIMIT 0")){
                if(r.next())return false;
            }
        }
        for(String name:refs.keySet())if(!Optional.of(ddl.get(name)).equals(MetadataReader.persistentDefinition(c,new String[]{name})))return false;
        return true;
    }
    public String proofFailure(){
        return switch(kind){
            case page -> "未确认有界投影及非空整数单列唯一排序键；游标方案需客户端传入上页键。";
            case group -> "未确认持久表、整数分组键、COUNT 列非空或日期列类型。";
            default -> "未确认两张持久 InnoDB 表、有界投影、两侧整数连接键或日期类型。";
        };
    }
    OptimizationCandidates alternatives(SqlRules.Matches matches,MetadataReader md,boolean validDates){
        if(generated!=null)return choice(rule,generated,new Evidence.Span(0,query.sql().length()),0,requirement);
        var warnings=new ArrayList<String>();
        if(validDates && matches.ranges().size()==1){
            var m=matches.ranges().getFirst();
            if(m.predicate()==query.ast().getWhere()){
                var ranges=SqlRewriter.range(query,m,md,warnings);
                if(!ranges.isEmpty()){
                    var r=ranges.getFirst();
                    return choice(r.ruleCode(),r.candidateSql(),r.sourceSpan(),r.blockId(),r.preconditions().getFirst());
                }
            }
        }
        return new OptimizationCandidates(List.of(),List.of(new OptimizationCandidates.Skip("RANGE",null,
                validDates?"RANGE_UNPROVEN":"DATE_INTEGRITY_UNKNOWN",warnings.isEmpty()?"未证明日期完整性或列归属，不改写。":warnings.getFirst())));
    }
    private static OptimizationCandidates choice(String code,String sql,Evidence.Span span,int block,String reason){
        var edit=new OptimizationCandidates.Edit(code,block,span);
        return new OptimizationCandidates(List.of(new OptimizationCandidates.Choice("C1",sql,List.of(edit),List.of(reason))),List.of());
    }
}
