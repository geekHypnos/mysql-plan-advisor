package advisor.core;

import java.sql.Connection;
import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.select.*;

/** A group key comparison is movable only when it is constant over each group. */
final class GroupedHaving {
    private static final Set<String> INTEGERS=Set.of("tinyint","smallint","mediumint","int","bigint");
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持单表直接分组键和可确认语义的简单聚合。");}
    private static String name(String s){return SelectGuard.id(s).toLowerCase(Locale.ROOT);}
    private static boolean count(Expression e){return e instanceof Function && SelectGuard.tokens(e.toString()).equals(List.of("COUNT","(","*",")"));}
    private record Aggregate(String op,Column input,boolean distinct){
        String sql(){return op+"("+(distinct?"DISTINCT ":"")+(input==null?"*":SelectGuard.expr(input))+")";}
    }
    private static Aggregate aggregate(Expression e){
        if(count(e))return new Aggregate("COUNT",null,false);
        if(!(e instanceof Function f) || f.getName()==null || f.getParameters()==null ||
                f.getParameters().size()!=1 || !(f.getParameters().getFirst() instanceof Column col))return null;
        String op=f.getName().toUpperCase(Locale.ROOT);
        if(!Set.of("COUNT","SUM","AVG","MIN","MAX").contains(op))return null;
        var a=new Aggregate(op,col,f.isDistinct());
        return SelectGuard.tokens(a.sql()).equals(SelectGuard.tokens(f.toString()))?a:null;
    }
    static String aggregateProjection(Expression e){
        var a=aggregate(e);return a==null?null:a.sql();
    }
    private static String column(Column c,String owner){
        if(c.getTable()!=null && !owner.equals(c.getTable().getFullyQualifiedName()))throw unsupported();
        return name(c.getColumnName());
    }
    private static Expression child(Expression e){
        return e instanceof ParenthesedExpressionList<?> p && p.size()==1 && p.getFirst() instanceof Expression x?x:null;
    }
    private static ParenthesedExpressionList<?> list(InExpression in){
        if(!(in.getRightExpression() instanceof ParenthesedExpressionList<?> values) || values.isEmpty())throw unsupported();
        var typed=values.stream().filter(v->!(v instanceof NullValue)).toList();
        if(typed.isEmpty() || !(typed.stream().allMatch(LongValue.class::isInstance) ||
                typed.stream().allMatch(StringValue.class::isInstance)))throw unsupported();
        return values;
    }
    private static boolean exactText(String type,MetadataReader.TextDomain text){
        return Set.of("binary","varbinary").contains(type) || Set.of("char","varchar").contains(type) && text!=null &&
                "utf8mb4".equalsIgnoreCase(text.charset()) && "utf8mb4_0900_bin".equalsIgnoreCase(text.collation());
    }
    // Restrict both sides of the clause boundary to deterministic predicates.
    private static String filter(Expression e,String owner,Set<String> keys,Set<String> aliases,List<Aggregate> aggregates){
        if(child(e)!=null)return "("+filter(child(e),owner,keys,aliases,aggregates)+")";
        if(e instanceof AndExpression || e instanceof OrExpression){
            var b=(BinaryExpression)e;
            return filter(b.getLeftExpression(),owner,keys,aliases,aggregates)+(e instanceof AndExpression?" AND ":" OR ")+filter(b.getRightExpression(),owner,keys,aliases,aggregates);
        }
        Expression left;String right;
        if(e instanceof IsNullExpression n){left=n.getLeftExpression();right=n.isNot()?" IS NOT NULL":" IS NULL";}
        else if(e instanceof Between b){
            var lo=b.getBetweenExpressionStart();var hi=b.getBetweenExpressionEnd();
            if(!(lo instanceof LongValue && hi instanceof LongValue || lo instanceof StringValue && hi instanceof StringValue))
                throw unsupported();
            left=b.getLeftExpression();
            right=(b.isNot()?" NOT BETWEEN ":" BETWEEN ")+SelectGuard.expr(lo)+" AND "+SelectGuard.expr(hi);
        }
        else if(e instanceof InExpression in){
            left=in.getLeftExpression();
            right=(in.isNot()?" NOT IN (":" IN (")+list(in).stream()
                    .map(v->v instanceof NullValue?"NULL":SelectGuard.expr(v)).collect(java.util.stream.Collectors.joining(","))+")";
        }else if(e instanceof EqualsTo || e instanceof GreaterThan || e instanceof GreaterThanEquals || e instanceof MinorThan ||
                e instanceof MinorThanEquals || e instanceof NotEqualsTo){
            var b=(BinaryExpression)e;left=b.getLeftExpression();
            if(!(b.getRightExpression() instanceof LongValue || b.getRightExpression() instanceof StringValue))throw unsupported();
            right=" "+b.getStringExpression()+" "+SelectGuard.expr(b.getRightExpression());
        }else throw unsupported();
        if(left instanceof Column c){
            var k=column(c,owner);
            if(keys==null || keys.contains(k) || c.getTable()==null && aliases.contains(k))return SelectGuard.expr(c)+right;
        }else if(keys!=null){
            var a=aggregate(left);
            if(a!=null){if(a.input()!=null)column(a.input(),owner);aggregates.add(a);return a.sql()+right;}
        }
        throw unsupported();
    }
    private static boolean movable(Expression e,Set<String> keys,Map<String,String> types,Set<String> textKeys){
        if(child(e)!=null)return movable(child(e),keys,types,textKeys);
        if(e instanceof AndExpression || e instanceof OrExpression){
            var b=(BinaryExpression)e;
            return movable(b.getLeftExpression(),keys,types,textKeys) && movable(b.getRightExpression(),keys,types,textKeys);
        }
        var left=e instanceof IsNullExpression n?n.getLeftExpression():e instanceof InExpression in?in.getLeftExpression():
                e instanceof Between b?b.getLeftExpression():((BinaryExpression)e).getLeftExpression();
        if(!(left instanceof Column c) || !keys.contains(name(c.getColumnName())))return false;
        if(e instanceof IsNullExpression)return true;
        var key=name(c.getColumnName());
        java.util.function.Predicate<Object> typed=v->INTEGERS.contains(types.get(key)) && v instanceof LongValue ||
                textKeys.contains(key) && v instanceof StringValue;
        if(e instanceof InExpression in)return list(in).stream().allMatch(v->v instanceof NullValue || typed.test(v));
        if(e instanceof Between b)return typed.test(b.getBetweenExpressionStart()) && typed.test(b.getBetweenExpressionEnd());
        return typed.test(((BinaryExpression)e).getRightExpression());
    }
    static void conjuncts(Expression e,List<Expression> out){
        if(e instanceof AndExpression b){conjuncts(b.getLeftExpression(),out);conjuncts(b.getRightExpression(),out);}
        else if(child(e) instanceof AndExpression b)conjuncts(b,out);
        else out.add(e);
    }
    static OfflineSqlCandidate push(Connection c,String sql,PlainSelect p,Table table){
        if(c==null)throw new IllegalArgumentException("分组 HAVING 前移需要当前会话的基础表列元数据。");
        return prepare(sql,p,table).apply(c);
    }
    static java.util.function.Function<Connection,OfflineSqlCandidate> prepare(String sql,PlainSelect p,Table table){
        return prepare(sql,p,table,false);
    }
    static OfflineSqlCandidate preview(String sql){
        if(sql==null || sql.length()>10000 || !(OfflineInput.single(sql) instanceof PlainSelect p) || p.getHaving()==null ||
                p.getGroupBy()==null || p.getLimit()!=null || !(p.getFromItem() instanceof Table t) ||
                !SelectGuard.list(p.getJoins()).isEmpty())throw unsupported();
        return prepare(sql,p,t,true).apply(null);
    }
    private static java.util.function.Function<Connection,OfflineSqlCandidate> prepare(String sql,PlainSelect p,Table table,boolean preview){
        var owner=table.getAlias()==null?table.getName():table.getAlias().getName();
        var keys=new HashSet<String>();var aliases=new HashSet<String>();
        if(p.getGroupBy().getGroupByExpressionList()==null)throw unsupported();
        for(var key:p.getGroupBy().getGroupByExpressionList())
            if(!(key instanceof Column col) || !keys.add(column(col,owner)))throw unsupported();
        var aggregates=new ArrayList<Aggregate>();
        for(var i:p.getSelectItems()){
            if(i.getExpression() instanceof Column col && i.getAlias()==null && keys.contains(column(col,owner)))continue;
            var a=aggregate(i.getExpression());
            if(a==null)throw unsupported();
            if(a.input()!=null)column(a.input(),owner);
            aggregates.add(a);
            if(i.getAlias()==null)continue;
            var alias=name(i.getAlias().getName());
            if(keys.contains(alias) || !aliases.add(alias))throw unsupported();
        }
        for(var order:SelectGuard.list(p.getOrderByElements())){
            if(!(order.getExpression() instanceof Column col))throw unsupported();
            String k=column(col,owner);
            if(!keys.contains(k) && !(col.getTable()==null && aliases.contains(k)))throw unsupported();
        }
        if(p.getWhere()!=null)filter(p.getWhere(),owner,null,Set.of(),aggregates);
        String checkedHaving=filter(p.getHaving(),owner,keys,aliases,aggregates);

        // Locate clause boundaries in original UTF-16 text. Only the supported HAVING
        // is removed for the existing whole-token guard; every other clause must pass it.
        var bounds=boundaries(sql,p);
        int group=bounds.group(),having=bounds.having(),afterHaving=bounds.afterHaving(),end=bounds.end();
        if(group<0 || having<=group || !SelectGuard.tokens(sql.substring(afterHaving,end)).equals(SelectGuard.tokens(checkedHaving)))throw unsupported();
        SelectGuard.parseForGroupedHaving(sql.substring(0,having)+sql.substring(end));
        final int groupAt=group,havingAt=having,endAt=end;
        if(preview){
            var functions=new ArrayList<Aggregate>();
            filter(p.getHaving(),owner,keys,Set.of(),functions);
            if(!functions.isEmpty())throw unsupported();
            var span=ParsedQuery.extent(sql,p.getHaving());var raw=sql.substring(span.start(),span.end());
            if(!SelectGuard.tokens(raw).equals(SelectGuard.tokens(checkedHaving)))throw unsupported();
            String term=p.getWhere()!=null && p.getHaving() instanceof OrExpression?"("+raw+")":raw;
            String candidate=splice(sql,p,group,having,end,List.of(term),List.of());
            return ignored->new OfflineSqlCandidate("having",candidate,"SEMANTICS_CHANGE_PREVIEW",
                    List.of(Evidence.sql(span,"unverified_group_predicate",raw,"sql")),
                    List.of("仅按分组键的位置前移条件；没有验证列类型、排序规则或分组代表值，结果可能改变。仅离线预览。"));
        }
        return c->build(c,sql,p,table,owner,keys,aliases,aggregates,groupAt,havingAt,endAt);
    }
    private static OfflineSqlCandidate build(Connection c,String sql,PlainSelect p,Table table,String owner,
            Set<String> keys,Set<String> aliases,List<Aggregate> aggregates,int group,int having,int end){
        String tableName=table.getFullyQualifiedName();
        var types=new TreeMap<String,String>(String.CASE_INSENSITIVE_ORDER);
        var meta=MetadataReader.forComparisons(c,Set.of(tableName));
        meta.types().getOrDefault(tableName,Map.of()).forEach((k,v)->types.put(k,v.toLowerCase(Locale.ROOT)));
        var domains=new TreeMap<String,MetadataReader.TextDomain>(String.CASE_INSENSITIVE_ORDER);
        domains.putAll(meta.textDomains().getOrDefault(tableName,Map.of()));
        if(!types.keySet().containsAll(keys) || aliases.stream().anyMatch(types::containsKey))
            throw new IllegalArgumentException("未能确认持久表分组列，或聚合别名与基础列同名。");
        for(var a:aggregates){
            if(a.input()==null)continue;
            String col=column(a.input(),owner);String type=types.get(col);
            if(type==null || type.isBlank())throw new IllegalArgumentException("缺少聚合参数的基础列元数据。");
            if(a.op().equals("COUNT"))continue;
            boolean exact=INTEGERS.contains(type) || type.equals("decimal");
            boolean extremum=a.op().equals("MIN") || a.op().equals("MAX");
            if(!exact && !(extremum && exactText(type,domains.get(col))))
                throw new IllegalArgumentException("无法保证聚合在访问顺序改变后保持相同值："+a.op()+"("+col+")。");
        }
        var parts=new ArrayList<Expression>();conjuncts(p.getHaving(),parts);
        // A different access path may expose a different representative of a text
        // group, even when the moved predicate concerns another key.
        var nullKeys=new HashSet<String>();
        for(var part:parts){
            while(child(part)!=null)part=child(part);
            if(part instanceof IsNullExpression n && !n.isNot() && n.getLeftExpression() instanceof Column col)
                nullKeys.add(name(col.getColumnName()));
        }
        var textKeys=new HashSet<String>();
        for(String key:keys){
            if(exactText(types.get(key),domains.get(key)))textKeys.add(key);
            else if(!INTEGERS.contains(types.get(key)) && !nullKeys.contains(key))
                throw new IllegalArgumentException("分组键的值不能证明逐值相同（类型或排序规则）："+key);
        }
        var moved=new ArrayList<String>();var kept=new ArrayList<String>();var evidence=new ArrayList<Evidence>();
        for(var term:parts){
            var span=ParsedQuery.extent(sql,term);var raw=sql.substring(span.start(),span.end());
            if(!SelectGuard.tokens(raw).equals(SelectGuard.tokens(term.toString())))throw unsupported();
            if(movable(term,keys,types,textKeys)){
                moved.add("("+raw+")");evidence.add(Evidence.sql(span,"having_group_key",raw,"sql"));
            }else kept.add(raw);
        }
        if(moved.isEmpty())throw new IllegalArgumentException("没有可前移的分组键条件：聚合、混合 OR 或类型未证明。");
        return new OfflineSqlCandidate("having",splice(sql,p,group,having,end,moved,kept),"PENDING_VALIDATION",evidence,
                List.of("仅前移直接分组键的同类型比较、区间、常量列表或 NULL 检验；文本需证明逐值相同，聚合条件保留。"));
    }
    static String splice(String sql,PlainSelect p,int group,int having,int end,List<String> moved,List<String> kept){
        String head=sql.substring(0,group);
        if(p.getWhere()==null)head+="WHERE ";
        else{
            var span=ParsedQuery.extent(sql,p.getWhere());
            if(!sql.substring(span.end(),group).isBlank())throw unsupported();
            head=sql.substring(0,span.start())+"("+sql.substring(span.start(),span.end())+") AND ";
        }
        String candidate=head+String.join(" AND ",moved)+" "+sql.substring(group,having).stripTrailing();
        if(!kept.isEmpty())candidate+=" HAVING "+String.join(" AND ",kept);
        var suffix=sql.substring(end);
        if(!suffix.isEmpty() && !suffix.startsWith(";"))candidate+=" ";
        return candidate+suffix;
    }
    record Boundaries(int group,int having,int afterHaving,int end){}
    static Boundaries boundaries(String sql,PlainSelect p){
        int group=-1,having=-1,afterHaving=-1,end=sql.length(),depth=0;
        for(var t=p.getASTNode().jjtGetFirstToken();t!=null && t.kind!=0;t=t.next){
            if("(".equals(t.image))depth++;
            if(depth==0){
                if("GROUP".equalsIgnoreCase(t.image) && t.next!=null && "BY".equalsIgnoreCase(t.next.image))group=t.absoluteBegin-1;
                if("HAVING".equalsIgnoreCase(t.image)){having=t.absoluteBegin-1;afterHaving=t.absoluteEnd-1;}
                if(having>=0 && ("ORDER".equalsIgnoreCase(t.image) && t.next!=null && "BY".equalsIgnoreCase(t.next.image)
                        || ";".equals(t.image))){end=t.absoluteBegin-1;break;}
            }
            if(")".equals(t.image))depth--;
        }
        return new Boundaries(group,having,afterHaving,end);
    }
}
