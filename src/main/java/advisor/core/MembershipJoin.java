package advisor.core;

import java.sql.Connection;
import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.select.*;

/** Preserve row multiplicity and three-valued membership in a top-level WHERE conjunct. */
final class MembershipJoin {
    private record JoinKey(Column outer,Column inner){}
    private record Scope(Table table,Set<String> required){
        Scope(Table t){this(t,new TreeSet<>(String.CASE_INSENSITIVE_ORDER));}
        String owner(){return SelectGuard.id(QueryScope.visibleName(table));}
        String reference(Column col){
            if(col.getTable()!=null && !owner().equals(col.getTable().getFullyQualifiedName()))throw unsupported();
            String name=SelectGuard.id(col.getColumnName());
            required.add(name);return owner()+"."+name;
        }
        CreateTable definition(Connection c,Map<String,CreateTable> snapshots){
            var def=snapshots.computeIfAbsent(table.getFullyQualifiedName(),name->{
                String ddl=MetadataReader.persistentDefinition(c,name.split("\\.")).orElseThrow(MembershipJoin::unsupported);
                if(OfflineInput.mutation(ddl) instanceof CreateTable result)return result;
                throw unsupported();
            });
            var columns=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for(var col:SelectGuard.list(def.getColumnDefinitions()))columns.add(TableUniqueness.unquote(col.getColumnName()));
            // In particular, an absent unqualified inner name could be correlated in the input SQL.
            if(!columns.containsAll(required))throw unsupported();
            return def;
        }
    }

    static OfflineSqlCandidate rewrite(Connection c,String sql){
        return prepare(sql,false).apply(c);
    }
    private enum Mode { CHECKED, LOCAL_CHECKED, OFFLINE_REFERENCE }
    static OfflineSqlCandidate reference(String sql){
        return prepare(sql,Mode.OFFLINE_REFERENCE).apply(null);
    }
    static java.util.function.Function<Connection,OfflineSqlCandidate> prepare(String sql,boolean localTablesOnly){
        return prepare(sql,localTablesOnly?Mode.LOCAL_CHECKED:Mode.CHECKED);
    }
    private static java.util.function.Function<Connection,OfflineSqlCandidate> prepare(String sql,Mode mode){
        if(sql==null)throw unsupported();
        var originalTokens=SelectGuard.tokens(sql);
        if(originalTokens.contains("?"))throw new UnboundParameterException();
        if(!(OfflineInput.single(sql) instanceof PlainSelect outer) || !(outer.getFromItem() instanceof Table a))throw unsupported();
        var terms=new ArrayList<Expression>();
        if(outer.getWhere()!=null)conjuncts(outer.getWhere(),terms);
        var memberships=terms.stream().filter(e->exists(e)!=null || e instanceof InExpression in && in.getRightExpression() instanceof ParenthesedSelect).toList();
        if(memberships.isEmpty())throw new IllegalArgumentException("WHERE 的合取条件中没有可独立转换的 IN 或 EXISTS 子查询。");
        if(memberships.size()>1)throw new IllegalArgumentException("WHERE 中存在多个成员子查询，不能作为单个连接改写。");
        var target=memberships.getFirst();
        var exists=exists(target);
        var in=target instanceof InExpression i?i:null;
        boolean negative=exists!=null?(target instanceof NotExpression || exists.isNot()):in.isNot();
        if(mode==Mode.OFFLINE_REFERENCE && exists!=null)
            throw new IllegalArgumentException("固定版 sub2join 不转换 EXISTS 或 NOT EXISTS，保留原文。");
        var source=exists!=null?exists.getRightExpression():in.getRightExpression();
        if(!(source instanceof ParenthesedSelect sub) || !(sub.getSelect() instanceof PlainSelect inner) ||
                !(inner.getFromItem() instanceof Table b) || inner.getSelectItems().isEmpty())throw unsupported();
        if(mode!=Mode.CHECKED)for(Table table:List.of(a,b)){
            if(!MetadataReader.validName(table.getName()) ||
                    !SelectGuard.id(table.getName()).equals(table.getFullyQualifiedName()))throw unsupported();
        }
        var outside=new Scope(a);var inside=new Scope(b);
        if(outside.owner().equalsIgnoreCase(inside.owner()))throw unsupported();
        var keys=new ArrayList<JoinKey>();
        String innerFilter,rawMembership;
        var projection=inner.getSelectItem(0).getExpression();
        if(exists!=null){
            if(inner.getSelectItems().size()!=1)throw unsupported();
            if(projection instanceof Column col)inside.reference(col);
            else if(!(projection instanceof LongValue))throw unsupported();
            var nested=new ArrayList<Expression>();conjuncts(inner.getWhere(),nested);
            var local=new ArrayList<String>();
            for(var term:nested){
                if(term instanceof EqualsTo eq && eq.getLeftExpression() instanceof Column x && eq.getRightExpression() instanceof Column y){
                    Column l=x,r=y;
                    if(qualified(y,outside)){l=y;r=x;}
                    if(qualified(l,outside) && qualified(r,inside)){
                        keys.add(new JoinKey(l,r));continue;
                    }
                }
                local.add(filter(term,inside));
            }
            if(keys.isEmpty())throw new IllegalArgumentException("EXISTS 缺少明确限定的内外层等值关联键。");
            innerFilter=local.isEmpty()?null:"("+String.join(") AND (",local)+")";
            rawMembership=(negative?"NOT ":"")+"EXISTS (SELECT "+SelectGuard.expr(projection)+" FROM "+b+" WHERE "+SelectGuard.expr(inner.getWhere())+")";
        }else{
            boolean tuple=in.getLeftExpression() instanceof ParenthesedExpressionList<?>;
            List<?> operands=tuple?(ParenthesedExpressionList<?>)in.getLeftExpression():List.of(in.getLeftExpression());
            if(operands.size()!=inner.getSelectItems().size() || tuple && operands.size()<2)throw unsupported();
            var rawLeft=new StringJoiner(", ",tuple?"(":"",tuple?")":"");
            var rawRight=new StringJoiner(", ");
            for(int n=0;n<operands.size();n++){
                if(!(operands.get(n) instanceof Column l) || !(inner.getSelectItem(n).getExpression() instanceof Column r))throw unsupported();
                keys.add(new JoinKey(l,r));rawLeft.add(SelectGuard.expr(l));rawRight.add(SelectGuard.expr(r));
            }
            innerFilter=inner.getWhere()==null?null:filter(inner.getWhere(),inside);
            rawMembership=rawLeft.toString()+(negative?" NOT IN (SELECT ":" IN (SELECT ")+(inner.getDistinct()==null?"":"DISTINCT ")+rawRight+" FROM "+b+
                    (inner.getWhere()==null?"":" WHERE "+SelectGuard.expr(inner.getWhere()))+")";
        }
        var predicates=new StringJoiner(" AND ");var groupKeys=new StringJoiner(", ");
        var rightNames=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for(var k:keys){
            if(!rightNames.add(k.inner().getColumnName()))throw unsupported();
            String rhs=inside.reference(k.inner());
            groupKeys.add(rhs);predicates.add(outside.reference(k.outer())+" = "+rhs);
        }
        var rawSelect=new StringJoiner(", ");var boundSelect=new StringJoiner(", ");
        var projected=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var labels=new TreeMap<String,List<Column>>(String.CASE_INSENSITIVE_ORDER);
        for(var item:outer.getSelectItems()){
            if(item.getExpression() instanceof AllColumns star){
                if(outer.getSelectItems().size()!=1 || item.getAlias()!=null)throw unsupported();
                String bound=outside.owner()+".*";
                if(star instanceof AllTableColumns qualified){
                    if(!outside.owner().equals(qualified.getTable().getFullyQualifiedName()))throw unsupported();
                    rawSelect.add(bound);
                }else rawSelect.add("*");
                boundSelect.add(bound);continue;
            }
            if(!(item.getExpression() instanceof Column col))throw unsupported();
            var alias=item.getAlias();
            String suffix=alias==null?"":(alias.isUseAs()?" AS ":" ")+SelectGuard.id(alias.getName());
            rawSelect.add(SelectGuard.expr(col)+suffix);boundSelect.add(outside.reference(col)+suffix);
            projected.add(col.getColumnName());
            labels.computeIfAbsent(alias==null?col.getColumnName():alias.getName(),unused->new ArrayList<>()).add(col);
        }
        var rawOrder=new StringJoiner(", ");var boundOrder=new StringJoiner(", ");
        for(var term:SelectGuard.list(outer.getOrderByElements())){
            if(!(term.getExpression() instanceof Column col))throw unsupported();
            String direction=term.isAscDescPresent()?(term.isAsc()?" ASC":" DESC"):"";
            rawOrder.add(SelectGuard.expr(col)+direction);
            var named=col.getTable()!=null?null:labels.get(col.getColumnName());
            if(named!=null && named.size()!=1)throw unsupported();
            var key=named==null?col:named.getFirst();
            if(outer.getDistinct()!=null && !(outer.getSelectItem(0).getExpression() instanceof AllColumns) &&
                    !projected.contains(key.getColumnName()))throw unsupported();
            boundOrder.add(outside.reference(key)+direction);
        }

        var filters=new ArrayList<String>();
        for(var term:terms)if(term!=target)filters.add(filter(term,outside));
        String end=sql.stripTrailing().endsWith(";")?";":"";
        String select=outer.getDistinct()==null?"SELECT ":"SELECT DISTINCT ";
        String expected=select+rawSelect+" FROM "+a+" WHERE "+originalWhere(outer.getWhere(),target,rawMembership)
                +(rawOrder.length()==0?"":" ORDER BY "+rawOrder)+end;
        // Unsupported modifiers, LIMIT, GROUP and locking clauses cannot disappear.
        if(!originalTokens.equals(SelectGuard.tokens(expected)))throw unsupported();
        String head=select+boundSelect+" FROM "+a;
        String suffix=(boundOrder.length()==0?"":" ORDER BY "+boundOrder)+end;
        String on=" ON "+predicates;
        var directFilters=new ArrayList<>(filters);
        if(innerFilter!=null)directFilters.add(innerFilter);
        String directCandidate=head+" INNER JOIN "+b+on+where(directFilters)+suffix;
        // Validate all table syntax and generated identifiers before inspecting the borrowed connection.
        SelectGuard.parseForStarExpansion(directCandidate);
        Evidence evidence;
        if(exists==null){
            if(sub.getASTNode()==null)throw unsupported();
            var startKey=OfflineInput.fragment(sql,keys.getFirst().outer()).span();
            int start=startKey.start(),endSub=ParsedQuery.span(sub).end();
            if(keys.size()>1)start=ParsedQuery.enclosing(sql,new Evidence.Span(start,
                    OfflineInput.fragment(sql,keys.getLast().outer()).span().end())).start();
            evidence=Evidence.sql(new Evidence.Span(start,endSub),"membership",sql.substring(start,endSub),"sql");
        }
        else{
            if(sub.getASTNode()==null)throw unsupported();
            var endSub=ParsedQuery.span(sub);
            int start=ParsedQuery.beforeKeyword(sql,endSub.start(),"EXISTS");
            if(negative)start=ParsedQuery.beforeKeyword(sql,start,"NOT");
            evidence=Evidence.sql(new Evidence.Span(start,endSub.end()),"membership",sql.substring(start,endSub.end()),"sql");
        }
        if(!SelectGuard.tokens((String)evidence.value()).equals(SelectGuard.tokens(rawMembership)))throw unsupported();
        if(mode==Mode.OFFLINE_REFERENCE){
            if(keys.size()!=1 || a.getName().equalsIgnoreCase(b.getName()))
                throw new IllegalArgumentException("固定版对照只支持不同基础表之间的单列 IN 或 NOT IN。");
            var reference=fixedReference(outer,inner,target,keys.getFirst(),negative,evidence);
            return ignored->reference;
        }
        return c->{
            // Only a structurally eligible input should ask the caller for a catalog.
            if(c==null)throw new IllegalArgumentException("改写成员子查询需要当前会话的持久表元数据。");
            var snapshots=new HashMap<String,CreateTable>();
            var outerDef=outside.definition(c,snapshots);
            var def=inside.definition(c,snapshots);
            if(!TableUniqueness.innodb(def))throw unsupported();
            boolean trustedOuter=TableUniqueness.innodb(outerDef),nullable=false;
            var notFalse=new StringJoiner(" AND ");
            for(var k:keys){
                var outerDomain=TableUniqueness.membershipDomain(outerDef,k.outer().getColumnName());
                var innerDomain=TableUniqueness.membershipDomain(def,k.inner().getColumnName());
                if(outerDomain==null || innerDomain==null || !outerDomain.family().equals(innerDomain.family()))
                    throw new IllegalArgumentException("无法确认内外层关联键的比较类型相容。");
                if(negative && exists==null){
                    String l=outside.owner()+"."+k.outer().getColumnName(),r=inside.owner()+"."+k.inner().getColumnName();
                    String component=l+" = "+r;
                    boolean leftNull=!trustedOuter || !outerDomain.notNull(),rightNull=!innerDomain.notNull();
                    if(leftNull)component+=" OR "+l+" IS NULL";
                    if(rightNull)component+=" OR "+r+" IS NULL";
                    nullable|=leftNull || rightNull;
                    notFalse.add(leftNull || rightNull?"("+component+")":component);
                }
            }
            var first=keys.getFirst();
            String rhs=inside.owner()+"."+first.inner().getColumnName();
            String reason,candidate=directCandidate;
            if(negative){
                var kept=new ArrayList<>(filters);
                String join;
                if(exists!=null || !nullable){
                    kept.add(rhs+" IS NULL");
                    join=b+on+(innerFilter==null?"":exists!=null?" AND "+innerFilter:" AND ("+innerFilter+")");
                    reason="反连接只保留未命中的外层行；内层过滤保留在 ON。";
                }else{
                    // A tuple blocks NOT IN only when no component comparison is FALSE.
                    // The marker distinguishes such a match from a null-extended row.
                    String marker="advisor_present";
                    for(int n=1;rightNames.contains(marker);n++)marker="advisor_present_"+n;
                    kept.add(inside.owner()+"."+marker+" IS NULL");
                    join=groupedKeys(b,inside.owner(),groupKeys.toString(),", 1 AS "+marker,innerFilter)+" ON "+notFalse;
                    reason="逐列区分不等和 UNKNOWN；内层为空时保留所有外层行。";
                }
                candidate=head+" LEFT JOIN "+join+where(kept)+suffix;
            }else if(TableUniqueness.keys(def).stream().noneMatch(k->
                    rightNames.containsAll(k.columns()))){
                // Deduplicate the filtered inner keys, never the outer projection.
                candidate=head+" INNER JOIN "+groupedKeys(b,inside.owner(),groupKeys.toString(),"",innerFilter)+on+where(filters)+suffix;
                reason="先过滤内表并按同一比较域的键去重，避免同一外表行重复匹配。";
            }else reason="内表等值条件包含完整唯一键；NULL 不会产生等值匹配。";
            SelectGuard.parseForStarExpansion(candidate);
            return new OfflineSqlCandidate("sub2join",candidate,"PENDING_VALIDATION",List.of(evidence),
                    List.of(reason+"结构变化后须重验，不保证提速。"));
        };
    }
    // c12ae96 sub2Join with an assumed complete column catalog. Only called
    // after binding and token checks above. Never used by the checked generator.
    private static OfflineSqlCandidate fixedReference(PlainSelect outer,PlainSelect inner,Expression target,
                                                       JoinKey key,boolean negative,Evidence evidence){
        var a=(Table)outer.getFromItem();
        var b=(Table)inner.getFromItem();
        var notes=new ArrayList<String>();
        notes.add("仅对照固定版回调；假设列字典完整，未读取表结构，不能执行或作为优化收益。");
        if(negative)notes.add("NOT IN 被替换为等号，但内表未加入 FROM，产生作用域外引用，不是反连接。");
        else notes.add("固定版不对内表去重，重复键可能增加结果行数。");
        if(a.getAlias()!=null || b.getAlias()!=null)
            notes.add("固定版按表名补列前缀，可能绕过别名而产生无效引用。");
        if(inner.getWhere() instanceof OrExpression)
            notes.add("固定版追加内层 OR 条件时没有补括号，AND 和 OR 的优先级可能改变结果。");
        var projections=new StringJoiner(", ");
        for(var item:outer.getSelectItems()){
            var expr=item.getExpression();
            String name=expr instanceof AllTableColumns?expr.toString():a.getName()+"."+
                    (expr instanceof Column c?c.getColumnName():"*");
            projections.add(name+(item.getAlias()==null?"":" AS "+item.getAlias().getName()));
        }
        String equality=a.getName()+"."+key.outer().getColumnName()+" = "+b.getName()+"."+key.inner().getColumnName();
        var text=new StringBuilder(outer.getDistinct()==null?"SELECT ":"SELECT DISTINCT ").append(projections)
                .append(" FROM ").append(fixedTable(a));
        if(!negative)text.append(", ").append(fixedTable(b));
        text.append(" WHERE ").append(originalWhere(outer.getWhere(),target,equality));
        if(inner.getWhere()!=null)text.append(" AND ").append(fixedInner(inner.getWhere(),b.getName()));
        var order=new StringJoiner(", ");
        for(var term:SelectGuard.list(outer.getOrderByElements()))
            order.add(SelectGuard.expr(term.getExpression())+(term.isAscDescPresent() && !term.isAsc()?" DESC":" ASC"));
        if(order.length()>0)text.append(" ORDER BY ").append(order);
        notes.add("外层未限定列及部分内层条件保留原拼写，合并后可能出现列名歧义。");
        return new OfflineSqlCandidate("sub2join",text.toString(),"SEMANTICS_CHANGE_PREVIEW",List.of(evidence),notes);
    }
    private static String fixedTable(Table t){
        return t.getName()+(t.getAlias()==null?"":" AS "+t.getAlias().getName());
    }
    // The pinned visitor qualifies ComparisonExpr operands only, not IS or BETWEEN.
    private static String fixedInner(Expression e,String table){
        if(child(e)!=null)return "("+fixedInner(child(e),table)+")";
        if(e instanceof AndExpression || e instanceof OrExpression){
            var bin=(BinaryExpression)e;
            return fixedInner(bin.getLeftExpression(),table)+" "+bin.getStringExpression()+" "+fixedInner(bin.getRightExpression(),table);
        }
        if(e instanceof IsNullExpression || e instanceof Between)return SelectGuard.expr(e);
        if(e instanceof BinaryExpression bin)
            return fixedOperand(bin.getLeftExpression(),table)+" "+bin.getStringExpression()+" "+fixedOperand(bin.getRightExpression(),table);
        if(e instanceof InExpression in && in.getRightExpression() instanceof ParenthesedExpressionList<?> values){
            var items=new StringJoiner(", ");
            for(var v:values)items.add(literal(v));
            return fixedOperand(in.getLeftExpression(),table)+" IN ("+items+")";
        }
        throw unsupported();
    }
    private static String fixedOperand(Expression e,String table){
        return e instanceof Column c?table+"."+c.getColumnName():literal(e);
    }
    private static ExistsExpression exists(Expression e){
        if(e instanceof ExistsExpression x)return x;
        return e instanceof NotExpression n && n.getExpression() instanceof ExistsExpression x?x:null;
    }
    private static boolean qualified(Column c,Scope scope){
        return c.getTable()!=null && scope.owner().equals(c.getTable().getFullyQualifiedName());
    }
    private static String groupedKeys(Table table,String owner,String key,String extra,String filter){
        return "(SELECT "+key+extra+" FROM "+table+(filter==null?"":" WHERE "+filter)+" GROUP BY "+key+") AS "+owner;
    }
    private static String where(List<String> filters){
        return switch(filters.size()){
            case 0 -> "";
            case 1 -> " WHERE "+filters.getFirst();
            default -> " WHERE ("+String.join(") AND (",filters)+")";
        };
    }
    private static Expression child(Expression e){
        return e instanceof ParenthesedExpressionList<?> l && l.size()==1 && l.getFirst() instanceof Expression inner?inner:null;
    }
    private static void conjuncts(Expression e,List<Expression> out){
        if(e==null)throw unsupported();
        if(e instanceof AndExpression a){conjuncts(a.getLeftExpression(),out);conjuncts(a.getRightExpression(),out);}
        else if(child(e)!=null)conjuncts(child(e),out);
        else out.add(e);
    }
    private static String originalWhere(Expression e,Expression target,String raw){
        if(e==target)return raw;
        if(e instanceof AndExpression a)return originalWhere(a.getLeftExpression(),target,raw)+" AND "+originalWhere(a.getRightExpression(),target,raw);
        if(child(e)!=null)return "("+originalWhere(child(e),target,raw)+")";
        return SelectGuard.expr(e);
    }
    private static String filter(Expression e,Scope scope){
        if(child(e)!=null)return "("+filter(child(e),scope)+")";
        if(e instanceof AndExpression || e instanceof OrExpression){
            var b=(BinaryExpression)e;
            return filter(b.getLeftExpression(),scope)+" "+b.getStringExpression()+" "+filter(b.getRightExpression(),scope);
        }
        if(e instanceof EqualsTo || e instanceof NotEqualsTo || e instanceof GreaterThan || e instanceof GreaterThanEquals ||
                e instanceof MinorThan || e instanceof MinorThanEquals){
            var b=(BinaryExpression)e;
            return operand(b.getLeftExpression(),scope)+" "+b.getStringExpression()+" "+operand(b.getRightExpression(),scope);
        }
        if(e instanceof IsNullExpression n && n.getLeftExpression() instanceof Column col)
            return scope.reference(col)+(n.isNot()?" IS NOT NULL":" IS NULL");
        if(e instanceof Between b && b.getLeftExpression() instanceof Column col)
            return scope.reference(col)+(b.isNot()?" NOT BETWEEN ":" BETWEEN ")+literal(b.getBetweenExpressionStart())+" AND "+literal(b.getBetweenExpressionEnd());
        if(e instanceof InExpression in && !in.isNot() && in.getLeftExpression() instanceof Column col &&
                in.getRightExpression() instanceof ParenthesedExpressionList<?> values && !values.isEmpty()){
            var members=new StringJoiner(", ");for(var value:values)members.add(literal(value));
            return scope.reference(col)+" IN ("+members+")";
        }
        throw unsupported();
    }
    private static String operand(Expression e,Scope scope){
        return e instanceof Column col?scope.reference(col):literal(e);
    }
    private static String literal(Object e){
        if(e instanceof LongValue n)return SelectGuard.expr(n);
        if(e instanceof StringValue v)return SelectGuard.expr(v);
        throw unsupported();
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("需要合取位置的 IN/NOT IN 或显式内外键等值关联的 EXISTS/NOT EXISTS、当前基础表上比较域一致的整数、DATE、DATETIME、定点列或同类型同宽度的短二进制列及可确认的 InnoDB 内表。");}
}
