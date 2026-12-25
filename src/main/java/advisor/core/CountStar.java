package advisor.core;

import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.select.*;

/** Preserve both count values and projection labels. Never execute application SQL. */
final class CountStar {
    private static final String ID="[A-Za-z_][A-Za-z_0-9]*", WS="[ \\t\\r\\n]*";
    // No whitespace before '(' (MySQL function resolution), quotes, comments or expressions.
    private static final Pattern SIMPLE=Pattern.compile("(?i)COUNT\\("+WS+"(?:"+ID+WS+"\\."+WS+"){0,2}"+ID+WS+"\\)");
    private record Match(Evidence function,Evidence argument,Table owner,String column,boolean anonymous,Evidence filterProof, Evidence rangeProof){
        String spelling(){return (String)function.value();}
    }
    static boolean safeLabel(String label){return label!=null && label.length()<=256 && SIMPLE.matcher(label).matches();}

    static OfflineSqlCandidate expand(Connection c,String sql)throws SQLException{
        return expandWith(new StarExpansion.Metadata(c),sql);
    }
    static OfflineSqlCandidate expandWith(StarExpansion.Metadata metadata,String sql)throws SQLException{
        var prepared=prepare(sql,false);
        if(metadata.borrowed==null)throw new IllegalArgumentException("该规则需要当前会话的表元数据；离线不推断。");
        return prepared.apply(metadata);
    }
    static StarExpansion.Prepared prepare(String sql,boolean localOnly){
        var sources=new ArrayList<Table>();
        var matches=new ArrayList<Match>();
        List<PlainSelect> branches;
        if(!(OfflineInput.single(sql) instanceof Select source))throw unsupported();
        try{branches=SelectGuard.predicateBranches(sql,source,true);}
        catch(UnboundParameterException bad){throw bad;}
        catch(IllegalArgumentException bad){
            explainOrdinal(sql,source);
            if(source instanceof PlainSelect p && p.getGroupBy()!=null)return grouped(sql,p);
            throw bad;
        }
        boolean skippedOuter=false,alreadyStar=false;
        // All branches, including the last union operand, are validated before the
        // first JDBC request. Only top-level COUNT projections are candidates.
        for(var p:branches){
            if(ColumnResolver.resolve(new ParsedQuery(sql,p),Map.of()).blockCount()!=1)throw unsupported();
            boolean counts=p.getSelectItems().stream().anyMatch(i->i.getExpression() instanceof Function f && "COUNT".equalsIgnoreCase(f.getName()));
            if(!counts && !localOnly)continue;
            if(localOnly && p.getLimit()!=null)throw unsupported();
            if(!(p.getFromItem() instanceof Table first))throw unsupported();
            var tables=new ArrayList<Table>();tables.add(first);
            var active=new ArrayList<Table>();active.add(first);
            Set<Table> nullExtended=Collections.newSetFromMap(new IdentityHashMap<>());
            for(var join:SelectGuard.list(p.getJoins())){
                if(!(join.getRightItem() instanceof Table right) || join.isFull())throw unsupported();
                // Explicit JOIN binds tighter than a comma. A RIGHT JOIN extends
                // only its active left operand, not a preceding comma-separated table.
                if(join.isSimple())active.clear();
                else if(join.isLeft())nullExtended.add(right);
                else if(join.isRight())nullExtended.addAll(active);
                active.add(right);tables.add(right);
            }
            StarExpansion.checkNames(tables);
            // The workload grants metadata access only for a fully local statement,
            // including uncounted join operands and UNION branches without a COUNT.
            if(localOnly){
                tables.forEach(StarExpansion::requireLocal);
                sources.addAll(tables);
            }
            if(!counts)continue;
            var filtered=new IdentityHashMap<Table,Map<String,Evidence>>();
            var ranges=new HashMap<String,Evidence>();
            nonNullFilters(sql,p.getWhere(),tables,filtered,ranges);
            for(var item:p.getSelectItems()){
                if(!(item.getExpression() instanceof Function f) || !"COUNT".equalsIgnoreCase(f.getName()))continue;
                var fun=OfflineInput.fragment(sql,f);String raw=(String)fun.value();
                if(raw.matches("(?i)COUNT\\("+WS+"\\*"+WS+"\\)")){alreadyStar=true;continue;}
                if(!SIMPLE.matcher(raw).matches() || f.getParameters()==null || f.getParameters().size()!=1 ||
                        !(f.getParameters().getFirst() instanceof Column col) || col.getTable()==null && tables.size()!=1 ||
                        !SelectGuard.tokens(raw).equals(SelectGuard.tokens("COUNT("+col.getFullyQualifiedName()+")")))throw unsupported();
                var owner=col.getTable()==null?first:StarExpansion.bind(col.getTable(),tables);
                var proof=filtered.getOrDefault(owner,Map.of()).get(col.getColumnName().toLowerCase(Locale.ROOT));
                if(proof==null && nullExtended.contains(owner)){skippedOuter=true;continue;}
                matches.add(new Match(fun,OfflineInput.fragment(sql,col),owner,col.getColumnName(),item.getAlias()==null,proof,
                        ranges.get(col.getColumnName().toLowerCase(Locale.ROOT))));
            }
        }
        if(matches.isEmpty()){
            if(skippedOuter)throw new IllegalArgumentException("COUNT 的列来自外连接可补 NULL 的一侧，基础列 NOT NULL 不足以改写。");
            if(alreadyStar)throw new IllegalArgumentException("计数投影已经使用 COUNT(*)，没有需要替换的列参数。");
            throw unsupported();
        }
        return metadata->{
            sources.forEach(metadata::confirm);
            return build(metadata.borrowed,sql,matches,metadata);
        };
    }
    // WHERE is evaluated after null extension. Never infer this from ON, OR, or another block.
    private static void nonNullFilters(String sql,Expression e,List<Table> tables,Map<Table,Map<String,Evidence>> out,Map<String,Evidence> ranges){
        if(e instanceof AndExpression a){
            nonNullFilters(sql,a.getLeftExpression(),tables,out,ranges);nonNullFilters(sql,a.getRightExpression(),tables,out,ranges);
        }else if(e instanceof ParenthesedExpressionList<?> p && p.size()==1)nonNullFilters(sql,p.getFirst(),tables,out,ranges);
        else if(e instanceof IsNullExpression n && n.isNot() && n.getLeftExpression() instanceof Column c){
            if(c.getTable()==null && tables.size()!=1)return;
            var owner=c.getTable()==null?tables.getFirst():StarExpansion.bind(c.getTable(),tables);
            var span=OfflineInput.fragment(sql,n).span();
            out.computeIfAbsent(owner,k->new HashMap<>()).putIfAbsent(c.getColumnName().toLowerCase(Locale.ROOT),
                    Evidence.sql(span,"non_null_filter",sql.substring(span.start(),span.end()),"sql"));
        // A single-table comparison can only be TRUE for a non-null operand.
        }else if(tables.size()==1 && e instanceof BinaryExpression b && (b instanceof EqualsTo || b instanceof GreaterThan ||
                b instanceof GreaterThanEquals || b instanceof MinorThan || b instanceof MinorThanEquals)){
            Expression left=b.getLeftExpression(),right=b.getRightExpression();
            if(right instanceof Column){left=b.getRightExpression();right=b.getLeftExpression();}
            if(!(left instanceof Column col) || ConstantFilter.integer(right).filter(n->n.bitLength()<=31).isEmpty())return;
            if(col.getTable()!=null && !col.getTable().getFullyQualifiedName().equals(QueryScope.visibleName(tables.getFirst())))return;
            var span=OfflineInput.fragment(sql,b).span();
            ranges.putIfAbsent(col.getColumnName().toLowerCase(Locale.ROOT),
                    Evidence.sql(span,"non_null_int_filter",sql.substring(span.start(),span.end()),"sql"));
        }
    }
    // Metadata-only fallback. Never widen the guard shared with executable shapes.
    private static StarExpansion.Prepared grouped(String sql,PlainSelect p){
        if(!(p.getFromItem() instanceof Table first) || p.getGroupBy()==null)throw unsupported();
        var tables=new ArrayList<Table>();tables.add(first);
        var joins=SelectGuard.list(p.getJoins());
        if(joins.size()>2)throw unsupported();
        for(var j:joins){
            if(!(j.getRightItem() instanceof Table t) || j.isSimple() || j.isLeft() || j.isRight() ||
                    j.isFull() || j.isOuter() || j.isNatural() || j.isCross() || j.isStraight() ||
                    j.getOnExpressions().size()!=1 || !(j.getOnExpressions().iterator().next() instanceof EqualsTo eq)
                    || !(eq.getLeftExpression() instanceof Column) || !(eq.getRightExpression() instanceof Column))
                throw unsupported();
            tables.add(t);
        }
        tables.forEach(StarExpansion::requireLocal);
        StarExpansion.checkNames(tables);
        String from=SelectGuard.indexTables(first,joins);
        Function count;
        String expected;
        var item=p.getSelectItem(0);
        if(p.getHaving() instanceof GreaterThan gt && gt.getRightExpression() instanceof LongValue n &&
                n.getStringValue().matches("[0-9]{1,9}") && gt.getLeftExpression() instanceof Function f &&
                item.getExpression() instanceof Column key && key.getTable()==null){
            count=f;
            String name=SelectGuard.id(key.getColumnName());
            expected="SELECT "+name+" FROM "+from+" GROUP BY "+name+" HAVING %s > "+n.getStringValue();
        }else if(joins.isEmpty() && p.getSelectItems().size()==2 &&
                item.getExpression() instanceof Function hour && "HOUR".equalsIgnoreCase(hour.getName()) &&
                hour.getParameters()!=null && hour.getParameters().size()==1 &&
                hour.getParameters().getFirst() instanceof Column time && time.getTable()==null &&
                p.getSelectItem(1).getExpression() instanceof Function f &&
                item.getAlias()!=null && p.getSelectItem(1).getAlias()!=null){
            count=f;
            if(!((String)OfflineInput.fragment(sql,hour).value()).regionMatches(true,0,"HOUR(",0,5))throw unsupported();
            String key="HOUR("+SelectGuard.id(time.getColumnName())+")";
            expected="SELECT "+key+" AS "+SelectGuard.id(item.getAlias().getName())+" , %s AS "+
                    SelectGuard.id(p.getSelectItem(1).getAlias().getName())+" FROM "+from+" GROUP BY "+key;
        }else throw unsupported();
        if(!"COUNT".equalsIgnoreCase(count.getName()) || count.getParameters()==null ||
                count.getParameters().size()!=1 || !(count.getParameters().getFirst() instanceof Column col) ||
                col.getTable()!=null || !SIMPLE.matcher((String)OfflineInput.fragment(sql,count).value()).matches())throw unsupported();
        String name=SelectGuard.id(col.getColumnName());
        var input=SelectGuard.tokens(sql);
        if(input.getLast().equals(";"))expected+=";";
        if(!input.equals(SelectGuard.tokens(expected.formatted("COUNT("+name+")"))))throw unsupported();
        var arg=OfflineInput.fragment(sql,col);
        String candidate=sql.substring(0,arg.span().start())+"*"+sql.substring(arg.span().end());
        if(!SelectGuard.tokens(candidate).equals(SelectGuard.tokens(expected.formatted("COUNT(*)"))))throw unsupported();
        return metadata->{
            Table owner=null;
            for(var table:tables){
                if(!(OfflineInput.mutation(metadata.definition(table)) instanceof CreateTable ddl)
                        || SelectGuard.list(ddl.getColumnDefinitions()).isEmpty())throw unsupported();
                for(var c:ddl.getColumnDefinitions()){
                    if(!TableUniqueness.unquote(c.getColumnName()).equalsIgnoreCase(name))continue;
                    if(owner!=null)throw unsupported();
                    owner=table;
                }
            }
            if(owner==null || !nonNullColumns(metadata.borrowed,metadata.confirm(owner),List.of(name)).contains(name))
                throw unsupported();
            return new OfflineSqlCandidate("countstar",candidate,"PENDING_VALIDATION",List.of(arg),
                    List.of("仅限分组中的唯一非空计数列，无外连接补空；保留分组、过滤及输出标签。"));
        };
    }
    // Recognize only the complete single-table, single-column COUNT ... GROUP BY 1 form.
    // A numeric ordinal is not always invalid: it may refer to a non-aggregate projection.
    private static void explainOrdinal(String sql,Select source){
        if(!(source instanceof PlainSelect p) || p.getSelectItems().size()!=1 ||
                !(p.getFromItem() instanceof Table table) || table.getSchemaName()!=null ||
                !(p.getSelectItem(0).getExpression() instanceof Function f) || !"COUNT".equalsIgnoreCase(f.getName()) ||
                f.getParameters()==null || f.getParameters().size()!=1 || !(f.getParameters().getFirst() instanceof Column col) ||
                col.getTable()!=null && col.getTable().getSchemaName()!=null || p.getGroupBy()==null)return;
        var input=SelectGuard.tokens(sql);if(!input.isEmpty() && input.getLast().equals(";"))input.removeLast();
        String owner=table.getAlias()==null?table.getName():table.getAlias().getName();
        String from=table.getName()+(table.getAlias()==null?"":(table.getAlias().isUseAs()?" AS ":" ")+owner);
        if(input.equals(SelectGuard.tokens("SELECT COUNT("+col.getFullyQualifiedName()+") FROM "+from+" GROUP BY 1")))
            throw new InvalidCountGrouping(col.getTable()!=null && !owner.equalsIgnoreCase(col.getTable().getName()));
    }
    private static OfflineSqlCandidate build(Connection c,String sql,List<Match> matches,StarExpansion.Metadata metadata)throws SQLException{
        var byPhysical=new LinkedHashMap<String,List<Match>>();
        for(var m:matches)byPhysical.computeIfAbsent(m.owner.getFullyQualifiedName(),k->new ArrayList<>()).add(m);
        var quoted=new HashMap<String,String>();
        var proven=new HashMap<String,Set<String>>();
        for(var group:byPhysical.entrySet()){
            var targets=group.getValue();
            String table=metadata.confirm(targets.getFirst().owner);
            var names=new LinkedHashMap<String,String>();
            for(var m:targets)names.putIfAbsent(m.column.toLowerCase(Locale.ROOT),m.column);
            quoted.put(group.getKey(),table);
            proven.put(group.getKey(),nonNullColumns(c,table,names.values()));
        }
        var eligible=new ArrayList<Match>();
        var proofs=new LinkedHashSet<Evidence>();
        for(var m:matches){
            if(m.filterProof!=null)proofs.add(m.filterProof);
            else if(!proven.get(m.owner.getFullyQualifiedName()).contains(m.column)){
                if(m.rangeProof==null || !(OfflineInput.mutation(metadata.definition(m.owner)) instanceof CreateTable def)
                        || !"INT".equals(TableUniqueness.integerDomain(def,m.column)))continue;
                proofs.add(m.rangeProof);
            }
            eligible.add(m);
        }
        if(eligible.isEmpty())throw new IllegalArgumentException("无法证明基础列非空，按列计数与按行计数可能不同。");
        var bySource=new LinkedHashMap<String,List<Match>>();
        for(var m:eligible)if(m.anonymous){
            String table=quoted.get(m.owner.getFullyQualifiedName());
            String source=table+(m.owner.getAlias()==null?"":" AS "+VisibleColumns.quote(QueryScope.visibleName(m.owner)));
            bySource.computeIfAbsent(source,k->new ArrayList<>()).add(m);
        }
        var labels=new HashMap<Match,String>();
        for(var group:bySource.entrySet())labels.putAll(labels(c,group.getKey(),group.getValue()));
        var candidate=new StringBuilder(sql);
        for(var m:eligible.reversed()){
            if(m.anonymous)candidate.insert(m.function.span().end()," AS '"+labels.get(m)+"'");
            candidate.replace(m.argument.span().start(),m.argument.span().end(),"*");
        }
        SelectGuard.predicateBranches(candidate.toString(),true);
        var evidence=new LinkedHashSet<Evidence>();
        eligible.forEach(m->evidence.add(m.argument));
        evidence.addAll(proofs);
        return new OfflineSqlCandidate("countstar",candidate.toString(),"PENDING_VALIDATION",List.copyOf(evidence),
                List.of("只改写能证明在计数时非空的列：基础列非空且不被外连接补空，或同一查询块 WHERE 明确排除了该列的 NULL；保持输出标签。"));

    }
    private static Set<String> nonNullColumns(Connection c,String table,Collection<String> names)throws SQLException{
        var projection=new StringJoiner(", ");names.forEach(n->projection.add(VisibleColumns.quote(n)));
        var proven=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        try(var st=c.createStatement();var rs=st.executeQuery("SELECT "+projection+" FROM "+table+" LIMIT 0")){
            var md=rs.getMetaData();
            if(md.getColumnCount()!=names.size())throw unsupported();
            int i=0;for(String name:names){
                if(!name.equalsIgnoreCase(md.getColumnLabel(++i)))throw unsupported();
                if(md.isNullable(i)==ResultSetMetaData.columnNoNulls)proven.add(name);
            }
        }
        return proven;
    }
    private static Map<Match,String> labels(Connection c,String table,List<Match> anonymous)throws SQLException{
        if(anonymous.isEmpty())return Map.of();
        var projection=new StringJoiner(", ");anonymous.forEach(m->projection.add(m.spelling()));
        var labels=new HashMap<Match,String>();
        try(var st=c.createStatement();var rs=st.executeQuery("SELECT "+projection+" FROM "+table+" WHERE 0 LIMIT 0")){
            var md=rs.getMetaData();
            if(md.getColumnCount()!=anonymous.size())throw unsupported();
            for(int i=0;i<anonymous.size();i++){
                var m=anonymous.get(i);String label=md.getColumnLabel(i+1);
                if(!safeLabel(label) || !SelectGuard.tokens(label).equals(SelectGuard.tokens(m.spelling())))
                    throw new IllegalArgumentException("无法保留原 COUNT 的输出列名，不生成候选。");
                labels.put(m,label);
            }
        }
        return labels;
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持可绑定的直接 COUNT(列) 或受限分组计数；不处理 DISTINCT 或无法区分的来源。");}
}
