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
    public enum Kind { rows,group,join,semi,page,join3,self,outer,exists,group2,page2,joinKeys,semiKeys,groupFilter,orKeys,yearCount;
        public boolean expanded(){return this==yearCount || this==orKeys || this==joinKeys || this==semiKeys || this==groupFilter;}
        public boolean business(){return expanded() || this==join3 || this==self || this==outer || this==exists || this==group2 || this==page2;}
    }
    public enum Issue {
        OR_SCOPE_LIMIT("当前仅比较单表最多两列的 2–16 个列等于非负整数条件，至少一列重复；不代表其他写法不等价。"),
        FILTER_DOMAIN_UNPROVEN("请核对过滤列的整数类型、符号及常量范围。"),
        GROUP_IN_UNPROVEN("仅支持精确 utf8mb4_0900_bin VARCHAR 分组键 IN、COUNT(*) 和可选的完整键升序。"),
        NO_MOVABLE_GROUP_KEY("只移动直接分组键，聚合条件保留在 HAVING。"),
        HAVING_SCOPE_UNSAFE("仅支持限定整数分组键等值及已投影 COUNT(*) 下限的合取。"),
        AGGREGATE_UNSUPPORTED("请按分组顺序投影直接键及独立 AS 标签的 COUNT 或 SUM。"),
        GROUP_DOMAIN_UNPROVEN("请核对整数列域、非负整数范围及标签与输入列的冲突。"),
        GROUP_FILTER_CONFLICT("同一整数列出现不同等值条件；请先核对过滤条件。"),
        GROUP_FILTER_REDUNDANT("WHERE 已有相同键条件，不为清理重复条件启动试验。"),
        PAGE_LIMIT_OUT_OF_RANGE("只比较 LIMIT offset,size，偏移量 1000–10000000，页长 1–10000。"),
        PAGE_FILTER_UNSUPPORTED("复合分页暂不支持过滤条件。"),
        ORDER_NOT_TOTAL("请用 2–4 个不同的排序列覆盖一个完整的主键或唯一键。"),
        ORDER_DOMAIN_UNPROVEN("排序列须为已确认非空的整数。"),
        ALIAS_NOT_VISIBLE("ON 只能引用当前可见且不冲突的表别名。"),
        COLUMN_NOT_BOUND("请用明确表别名限定直接列，并核对列名和有界类型。"),
        KEY_DOMAIN_MISMATCH("每条连接边的两列必须为同类型、同符号的整数。"),
        DATE_OWNER_UNPROVEN("WHERE 只接受指定侧的 DATETIME 日期等值；外连接须使用保留侧。"),
        CORRELATION_UNSUPPORTED("仅支持单个正向 EXISTS，内层 SELECT 1 且只有一个跨块整数等值条件。"),
        TABLE_UNPROVEN("不能确认持久 InnoDB 表身份，请核对表定义、遮蔽及只读授权。"),
        SHAPE_UNSUPPORTED("请核对显式连接数量、别名、直接投影和过滤条件。");
        private final String advice;
        Issue(String advice){this.advice=advice;}
        public String advice(){return advice;}
    }
    public static final class Invalid extends IllegalArgumentException {
        private final Issue issue;
        Invalid(Issue issue){super(issue.advice());this.issue=issue;}
        public String detailCode(){return issue.name();}
    }
    private record Edge(QueryFacts.Ref from,QueryFacts.Ref to){}
    private final List<Edge> edges=new ArrayList<>();
    private Map<Column,QueryFacts.Ref> bindings;
    private final ParsedQuery query;
    private final Kind kind;
    private final Map<String,Set<String>> refs=new LinkedHashMap<>();
    private final Table left;
    private final CompositePage compositePage;
    private CompositePage.Proof pageProof;
    CompositePage compositePage(){return compositePage;}
    private Table right,dateOwner;
    private String key,innerKey,date,count;
    private boolean year;
    private int countYear;
    private OrKeys orKeys;
    private JoinKeys joinKeys;
    private SemiKeys semiKeys;
    private GroupFilter groupFilter;
    private GroupPush groupPush;
    private final List<String> projection=new ArrayList<>();
    private String generated,rule,requirement;
    private AutomaticShape(Kind kind,ParsedQuery query){
        this.kind=kind;this.query=query;
        var q=query.ast();
        compositePage=kind==Kind.page2?CompositePage.match(query):null;
        if(compositePage!=null){
            left=table(q,true);
            refs.get(table()).addAll(compositePage.projection());
            return;
        }
        if(kind.expanded() && kind!=Kind.yearCount){
            require(q.getFromItem() instanceof Table && q.getSelectItems().size()<=8);
            left=(Table)q.getFromItem();
            if(kind==Kind.joinKeys){joinKeys=new JoinKeys(query);refs.putAll(joinKeys.refs());}
            else if(kind==Kind.semiKeys){semiKeys=new SemiKeys(query);refs.putAll(semiKeys.refs());}
            else if(kind==Kind.orKeys){orKeys=new OrKeys(query);refs.putAll(orKeys.refs());}
            else if(kind==Kind.groupFilter){groupFilter=new GroupFilter(query);refs.putAll(groupFilter.refs());}
            else throw unsupported();
            return;
        }
        boolean businessJoin=kind==Kind.join3 || kind==Kind.self || kind==Kind.outer;
        left=table(q,kind==Kind.join||kind==Kind.semi||businessJoin||kind==Kind.exists||kind==Kind.group2);
        require(q.getSelectItems().size()<=8 && q.getOffset()==null);
        if(kind!=Kind.group && kind!=Kind.group2)require(q.getGroupBy()==null && q.getHaving()==null);
        if(kind!=Kind.join && !businessJoin)require(list(q.getJoins()).isEmpty());
        if(kind!=Kind.page)require(q.getLimit()==null && q.getOrderByElements()==null);
        switch(kind){
            case yearCount -> annualCount(q);
            case group -> group(q);
            case group2 -> groupPush=GroupPush.match(query);
            case join -> join(q);
            case join3,self,outer -> businessJoin(q);
            case semi -> semi(q);
            case exists -> exists(q);
            case page -> page(q);
            default -> throw unsupported();
        }
    }
    static AutomaticShape parse(Kind kind,String sql){
        try{
            require(sql!=null && sql.length()<=10000 && tokens(sql).size()<=512);
            return new AutomaticShape(kind,kind==Kind.group2?parseGroupPush(sql):kind==Kind.page2?parsePageSource(sql):parseAutomaticSource(sql));
        }
        catch(Invalid | UnboundParameterException direct){throw direct;}
        catch(IllegalArgumentException outside){
            if(kind==Kind.group2)throw new Invalid(Issue.HAVING_SCOPE_UNSAFE);
            if(!kind.business())throw outside;
            throw new Invalid(kind==Kind.exists?Issue.CORRELATION_UNSUPPORTED:Issue.SHAPE_UNSUPPORTED);
        }
    }
    // Within each admitted grammar only these literal positions can vary. AST token images
    // preserve case, qualification, order directions, operators and the complete join topology.
    private record Signature(List<String> structure,List<Object> values){}
    private Signature replaySignature(){
        var shape=new ArrayList<String>();var values=new ArrayList<Object>();
        var root=query.ast().getASTNode();
        String prior="";
        for(var token=root.jjtGetFirstToken();token!=null;token=token.next){
            String text=token.image;
            if(token.kind==0 || ";".equals(text))break;
            if(date!=null && text.startsWith("'") && "=".equals(prior)){
                var day=java.time.LocalDate.parse(text.substring(1,text.length()-1));
                if(day.getYear()<1000 || day.getYear()>9999)throw unsupported();
                values.add(day);shape.add("<date>");
            }else if((kind==Kind.group2 && "=".equals(prior) ||
                    kind==Kind.page2 && prior.equalsIgnoreCase("LIMIT")) && text.matches("[0-9]+")){
                values.add(new java.math.BigInteger(text));shape.add("<integer>");
            }else shape.add(text);
            prior=text;
            if(token==root.jjtGetLastToken())break;
        }
        return new Signature(shape,values);
    }
    boolean sameReplayShape(AutomaticShape other){
        if(other==null || kind!=other.kind || !kind.business())return false;
        try{
            var a=replaySignature();var b=other.replaySignature();
            return !a.values.isEmpty() && a.structure.equals(b.structure) && !a.values.equals(b.values);
        }catch(java.time.DateTimeException | IllegalArgumentException invalid){return false;}
    }
    ParsedQuery query(){return query;}
    ParsedQuery parseGenerated(String sql){
        if(kind.expanded())require(sql.length()<=10000 && tokens(sql).size()<=512);
        if(countYear!=0){
            var span=query.extent(query.ast().getWhere());
            var start=java.time.LocalDate.of(countYear,1,1);
            String expected=query.sql().substring(0,span.start())+SqlRewriter.interval(date,start,start.plusYears(1))
                    +query.sql().substring(span.end());
            // The executor strips outer whitespace and the final statement delimiter only.
            require(sql.equals(expected) || sql.equals(expected.strip().replaceFirst(";$","").stripTrailing()));
            return parseAutomaticSource(sql);
        }
        if(groupFilter!=null)return parseForGroupedHaving(sql);
        return groupPush==null?parseForAnalysis(sql):parseGroupPush(sql);}
    public String table(){return left.getName();}
    public String planAlias(){return alias(left)==null?table():alias(left);}
    public String dateTable(){return dateOwner==null?null:dateOwner.getName();}
    public String dateColumn(){return date;}
    boolean business(){return kind.business();}
    public boolean expanded(){return kind.expanded();}
    public boolean ordered(){return groupFilter!=null && query.ast().getOrderByElements()!=null || kind==Kind.page || kind==Kind.page2;}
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
        require(year?(kind==Kind.group || kind==Kind.yearCount) && e.getRightExpression() instanceof LongValue:
                "DATE".equalsIgnoreCase(f.getName()) && e.getRightExpression() instanceof StringValue);
        require(f.getParameters()!=null && f.getParameters().size()==1);
        if(dateOwner==null)dateOwner=left;
        var arg=f.getParameters().getFirst();
        if(kind.business() && kind!=Kind.yearCount && (!(arg instanceof Column c) || c.getTable()==null ||
                !alias(dateOwner).equals(c.getTable().getFullyQualifiedName())))throw new Invalid(Issue.DATE_OWNER_UNPROVEN);
        date=column(arg,dateOwner);
    }
    // Keep COUNT(column) unchanged: a nullable argument must never become COUNT(*).
    private void annualCount(PlainSelect q){
        require(q.getHaving()==null && q.getSelectItems().size()==1 && q.getSelectItem(0).getAlias()==null);
        require(q.getSelectItem(0).getExpression() instanceof Function);
        var fn=(Function)q.getSelectItem(0).getExpression();
        require("COUNT".equalsIgnoreCase(fn.getName()) && !fn.isDistinct()
                && fn.getParameters()!=null && fn.getParameters().size()==1);
        column(fn.getParameters().getFirst(),left);
        dateFilter(q);
        require(year);
        var value=((LongValue)((EqualsTo)q.getWhere()).getRightExpression()).getStringValue();
        require(value.matches("[1-9][0-9]{3}") && !value.equals("9999"));
        countYear=Integer.parseInt(value);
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
    /** Use the resolver's per-ON visibility and logical owners; merge only physical DDL reads. */
    private QueryFacts.Ref bound(Expression value){
        require(value instanceof Column);
        var c=(Column)value;
        var ref=bindings.get(c);
        if(c.getTable()==null)throw new Invalid(Issue.COLUMN_NOT_BOUND);
        if(ref==null || ref.owner()==null || !ref.owner().alias().equals(c.getTable().getFullyQualifiedName()))
            throw new Invalid(Issue.ALIAS_NOT_VISIBLE);
        refs.get(ref.owner().table()).add(id(c.getColumnName()));
        return ref;
    }
    private Edge edge(Expression on,Table added){
        require(on instanceof EqualsTo);
        var eq=(EqualsTo)on;
        var a=bound(eq.getLeftExpression());
        var b=bound(eq.getRightExpression());
        boolean reverse=a.owner().alias().equals(alias(added));
        require(reverse!=b.owner().alias().equals(alias(added)));
        return reverse?new Edge(b,a):new Edge(a,b);
    }
    private void businessJoin(PlainSelect q){
        require(list(q.getJoins()).size()==(kind==Kind.join3?2:1));
        bindings=ColumnResolver.inspectSources(query).bindings();
        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        names.add(alias(left));
        for(var j:q.getJoins()){
            require(!j.isNatural() && !j.isCross() && !j.isSimple() && j.getRightItem() instanceof Table &&
                    list(j.getUsingColumns()).isEmpty() && j.getOnExpressions().size()==1);
            if(kind==Kind.outer)require(j.isLeft()!=j.isRight() && !j.isInner());
            else require(j.isInner() && !j.isLeft() && !j.isRight() && !j.isOuter());
            var added=(Table)j.getRightItem();
            if(kind==Kind.self){
                require(added.getSchemaName()==null && table().equals(added.getName()) && added.getAlias()!=null
                        && !id(alias(added)).equalsIgnoreCase("mpa_keys"));
            }else register(added,true);
            if(j.isRight())dateOwner=added;
            if(!names.add(alias(added)))throw new Invalid(Issue.ALIAS_NOT_VISIBLE);
            edges.add(edge(j.getOnExpressions().iterator().next(),added));
        }
        for(var item:q.getSelectItems()){
            require(item.getAlias()==null);
            bound(item.getExpression());
        }
        dateFilter(q);
    }
    private static String domain(Map<String,CreateTable> tables,QueryFacts.Ref ref){
        return TableUniqueness.integerDomain(tables.get(ref.owner().table()),ref.node().getColumnName());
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
        semiTarget("POSITIVE_IN_SEMIJOIN");
    }
    private void exists(PlainSelect q){
        project(q,false);
        require(q.getWhere() instanceof ExistsExpression);
        var x=(ExistsExpression)q.getWhere();
        require(!x.isNot() && x.getRightExpression() instanceof ParenthesedSelect);
        var nested=((ParenthesedSelect)x.getRightExpression()).getSelect();
        require(nested instanceof PlainSelect);
        var sub=(PlainSelect)nested;
        right=table(sub,true);
        require(!alias(left).equalsIgnoreCase(alias(right)) && sub.getSelectItems().size()==1 &&
                sub.getSelectItem(0).getAlias()==null && sub.getSelectItem(0).getExpression() instanceof LongValue n &&
                n.toString().equals("1") && sub.getGroupBy()==null && sub.getHaving()==null && sub.getLimit()==null &&
                sub.getOffset()==null && sub.getOrderByElements()==null && list(sub.getJoins()).isEmpty());
        bindings=ColumnResolver.inspectSources(query).bindings();
        var e=edge(sub.getWhere(),right);
        require(e.from().owner().block()==0 && e.to().owner().block()==1 && e.from().owner().alias().equals(alias(left)));
        edges.add(e);
        key=e.from().node().getColumnName();
        innerKey=e.to().node().getColumnName();
        semiTarget("POSITIVE_EXISTS_SEMIJOIN");
    }
    private void semiTarget(String code){
        String k=alias(right)+"."+innerKey;
        generate(code,"SELECT "+String.join(", ",projection)+" FROM "+table()+" "+alias(left)+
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
        var target=parseForAnalysis(sql);
        require(target.physicalTables().equals(query.physicalTables()));
        if(kind==Kind.exists){
            var q=target.ast();
            require(q.getSelectItems().stream().map(i->expr(i.getExpression())).toList().equals(projection)
                    && q.getJoins().size()==1 && q.getDistinct()==null && q.getWhere()==null);
            var join=q.getJoins().getFirst();
            var sub=(PlainSelect)((ParenthesedSelect)join.getRightItem()).getSelect();
            var k=alias(right)+"."+innerKey;
            require(join.isInner() && sub.getSelectItems().size()==1 && expr(sub.getSelectItem(0).getExpression()).equals(k)
                    && sub.getGroupBy()!=null && sub.getGroupBy().getGroupByExpressionList().size()==1
                    && sub.getGroupBy().getGroupByExpressionList().getFirst().toString().equals(k)
                    && join.getOnExpressions().iterator().next().toString().equals(alias(left)+"."+key+" = mpa_keys."+innerKey));
        }
        generated=sql;
    }
    boolean proven(Map<String,String> ddl){return definitionIssue(ddl)==null;}
    Issue definitionIssue(Map<String,String> ddl){
        pageProof=null;
        var tables=new HashMap<String,CreateTable>();
        for(var entry:refs.entrySet()){
            String name=entry.getKey(),text=ddl.get(name);
            if(text==null || !new CheckedRowQuery(name,entry.getValue(),null).definition(text,groupFilter==null?null:groupFilter.key()))return Issue.COLUMN_NOT_BOUND;
            tables.put(name,(CreateTable)OfflineInput.mutation(text));
        }
        if(orKeys!=null)return orKeys.prove(tables.get(table()));
        if(joinKeys!=null)return joinKeys.prove(tables);
        if(semiKeys!=null)return semiKeys.prove(tables);
        if(groupFilter!=null)return groupFilter.prove(tables.get(table()));
        var main=tables.get(table());
        if(groupPush!=null)return groupPush.prove(main);
        if(compositePage!=null){
            try{pageProof=compositePage.prove(main);return null;}
            catch(Invalid invalid){return invalid.issue;}
        }
        for(var edge:edges){
            var domain=domain(tables,edge.from());
            if(domain==null || !domain.equals(domain(tables,edge.to())))return Issue.KEY_DOMAIN_MISMATCH;
        }
        if(countYear==0 && edges.isEmpty() && !TableUniqueness.integer(main,key,ordered()))return Issue.TABLE_UNPROVEN;
        if(edges.isEmpty() && right!=null && !TableUniqueness.integer(tables.get(right.getName()),innerKey,false))return Issue.TABLE_UNPROVEN;
        if(count!=null && !TableUniqueness.integer(main,count,true))return Issue.TABLE_UNPROVEN;
        if(date!=null){
            var domain=TableUniqueness.membershipDomain(tables.get(dateTable()),date);
            if(domain==null || !(domain.family().startsWith("DATETIME") || year && domain.family().equals("DATE")))return Issue.DATE_OWNER_UNPROVEN;
        }
        return !ordered() || TableUniqueness.keys(main).stream().anyMatch(k->k.columns().size()==1 && key.equalsIgnoreCase(k.columns().getFirst()))?null:Issue.COLUMN_NOT_BOUND;
    }
    public boolean confirm(Connection c)throws SQLException{return confirmationIssue(c)==null;}
    public Issue confirmationIssue(Connection c)throws SQLException{
        var ddl=new LinkedHashMap<String,String>();
        for(String name:refs.keySet()){
            var text=MetadataReader.persistentDefinition(c,new String[]{name});
            if(text.isEmpty())return Issue.TABLE_UNPROVEN;
            ddl.put(name,text.get());
        }
        var issue=definitionIssue(ddl);
        if(issue!=null)return issue;
        for(String name:refs.keySet()){
            try(var s=c.createStatement();var r=s.executeQuery("SELECT 1 FROM "+VisibleColumns.quote(name)+" LIMIT 0")){
                if(r.next())return Issue.TABLE_UNPROVEN;
            }
        }
        for(String name:refs.keySet())if(!Optional.of(ddl.get(name)).equals(MetadataReader.persistentDefinition(c,new String[]{name})))return Issue.TABLE_UNPROVEN;
        return null;
    }
    public String proofFailure(){
        return switch(kind){
            case join3,self,outer,exists -> "请核对持久 InnoDB 表、限定列、同类型同符号整数连接键和 DATETIME 日期列。";
            case page2 -> "未确认有界投影及覆盖完整唯一键的非空整数全序。";
            case page -> "未确认有界投影及非空整数单列唯一排序键；游标方案需客户端传入上页键。";
            case orKeys -> Issue.OR_SCOPE_LIMIT.advice();
            case groupFilter -> Issue.GROUP_IN_UNPROVEN.advice();
            case group2 -> Issue.GROUP_DOMAIN_UNPROVEN.advice();
            case yearCount -> "仅限单表 COUNT(列)，YEAR 过滤列须为 DATE 或 DATETIME。";
            case group -> "未确认持久表、整数分组键、COUNT 列非空或日期列类型。";
            default -> "未确认两张持久 InnoDB 表、有界投影、两侧整数连接键或日期类型。";
        };
    }
    OptimizationCandidates fromReport(SqlRules.Matches matches,MetadataReader md,boolean validDates,
                                      com.fasterxml.jackson.databind.JsonNode plan,AnalysisReport report){
        if(countYear!=0 && validDates && !report.rewriteCandidates().isEmpty()){
            require(matches.ranges().size()==1 && report.rewriteCandidates().size()==1);
            var r=report.rewriteCandidates().getFirst();
            require(matches.ranges().getFirst().predicate()==query.ast().getWhere()
                    && r.ruleCode().equals("YEAR_EQ_TO_RANGE") && r.sourceSpan().equals(query.extent(query.ast().getWhere())));
            return choice(r.ruleCode(),r.candidateSql(),r.sourceSpan(),r.blockId(),r.preconditions().getFirst());
        }
        return orKeys!=null?orKeys.build(matches,report.rewriteCandidates()):alternatives(matches,md,validDates,plan);
    }
    OptimizationCandidates alternatives(SqlRules.Matches matches,MetadataReader md,boolean validDates){
        return alternatives(matches,md,validDates,null);
    }
    OptimizationCandidates alternatives(SqlRules.Matches matches,MetadataReader md,boolean validDates,
                                        com.fasterxml.jackson.databind.JsonNode plan){
        if(joinKeys!=null)return joinKeys.build(matches,md);
        if(semiKeys!=null)return semiKeys.build(matches,md);
        if(groupFilter!=null)return groupFilter.build(md);
        if(compositePage!=null)return compositePage.alternatives(pageProof,plan);
        if(groupPush!=null){
            var issue=definitionIssue(md.definitions());
            return issue==null?groupPush.build():GroupPush.skip(issue);
        }
        if(kind==Kind.exists)return choice(rule,generated,query.extent(query.ast().getWhere()),edges.getFirst().from().owner().block(),requirement);
        if(generated!=null)return choice(rule,generated,new Evidence.Span(0,query.sql().length()),0,requirement);
        var warnings=new ArrayList<String>();
        if(validDates && matches.ranges().size()==1){
            var m=matches.ranges().getFirst();
            if(m.predicate()==query.ast().getWhere()){
                var ranges=SqlRewriter.range(query,m,md,warnings);
                if(!ranges.isEmpty()){
                    var r=ranges.getFirst();
                    if(!edges.isEmpty()){
                        var span=query.extent(query.ast().getWhere());
                        require(span.equals(r.sourceSpan()) && r.candidateSql().startsWith(query.sql().substring(0,span.start()))
                                && r.candidateSql().endsWith(query.sql().substring(span.end()))
                                && parseForAnalysis(r.candidateSql()).physicalTables().equals(query.physicalTables()));
                    }
                    return choice(r.ruleCode(),r.candidateSql(),r.sourceSpan(),r.blockId(),r.preconditions().getFirst());
                }
            }
        }
        return new OptimizationCandidates(List.of(),List.of(new OptimizationCandidates.Skip("RANGE",null,
                validDates?"RANGE_UNPROVEN":"DATE_INTEGRITY_UNKNOWN",warnings.isEmpty()?"未证明日期完整性或列归属，不改写。":warnings.getFirst())));
    }
    static OptimizationCandidates choice(String code,String sql,Evidence.Span span,int block,String reason){
        var edit=new OptimizationCandidates.Edit(code,block,span);
        return new OptimizationCandidates(List.of(new OptimizationCandidates.Choice("C1",sql,List.of(edit),List.of(reason))),List.of());
    }
}
