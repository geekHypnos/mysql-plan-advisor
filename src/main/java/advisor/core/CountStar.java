package advisor.core;

import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.select.*;

/** Preserve both count values and projection labels. Never execute application SQL. */
final class CountStar {
    private static final String ID="[A-Za-z_][A-Za-z_0-9]*", WS="[ \\t\\r\\n]*";
    // No whitespace before '(' (MySQL function resolution), quotes, comments or expressions.
    private static final Pattern SIMPLE=Pattern.compile("(?i)COUNT\\("+WS+"(?:"+ID+WS+"\\."+WS+"){0,2}"+ID+WS+"\\)");
    private record Match(Evidence function,Evidence argument,Table owner,String column,boolean anonymous){
        String spelling(){return (String)function.value();}
    }
    static boolean safeLabel(String label){return label!=null && label.length()<=256 && SIMPLE.matcher(label).matches();}

    static OfflineSqlCandidate expand(Connection c,String sql)throws SQLException{
        var matches=new ArrayList<Match>();
        var branches=SelectGuard.predicateBranches(sql,true);
        boolean skippedOuter=false;
        // All branches, including the last union operand, are validated before the
        // first JDBC request. Only top-level COUNT projections are candidates.
        for(var p:branches){
            if(ColumnResolver.resolve(new ParsedQuery(sql,p),Map.of()).blockCount()!=1)throw unsupported();
            if(p.getSelectItems().stream().noneMatch(i->i.getExpression() instanceof Function f && "COUNT".equalsIgnoreCase(f.getName())))continue;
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
            for(var item:p.getSelectItems()){
                if(!(item.getExpression() instanceof Function f) || !"COUNT".equalsIgnoreCase(f.getName()))continue;
                var fun=OfflineInput.fragment(sql,f);String raw=(String)fun.value();
                if(raw.matches("(?i)COUNT\\("+WS+"\\*"+WS+"\\)"))continue;
                if(!SIMPLE.matcher(raw).matches() || f.getParameters()==null || f.getParameters().size()!=1 ||
                        !(f.getParameters().getFirst() instanceof Column col) || col.getTable()==null && tables.size()!=1 ||
                        !SelectGuard.tokens(raw).equals(SelectGuard.tokens("COUNT("+col.getFullyQualifiedName()+")")))throw unsupported();
                var owner=col.getTable()==null?first:StarExpansion.bind(col.getTable(),tables);
                if(nullExtended.contains(owner)){skippedOuter=true;continue;}
                matches.add(new Match(fun,OfflineInput.fragment(sql,col),owner,col.getColumnName(),item.getAlias()==null));
            }
        }
        if(matches.isEmpty()){
            if(skippedOuter)throw new IllegalArgumentException("COUNT 的列来自外连接可补 NULL 的一侧，基础列 NOT NULL 不足以改写。");
            throw unsupported();
        }
        var byPhysical=new LinkedHashMap<String,List<Match>>();
        for(var m:matches)byPhysical.computeIfAbsent(m.owner.getFullyQualifiedName(),k->new ArrayList<>()).add(m);
        var quoted=new HashMap<String,String>();
        var proven=new HashMap<String,Set<String>>();
        for(var group:byPhysical.entrySet()){
            var targets=group.getValue();
            String table=VisibleColumns.persistentName(c,targets.getFirst().owner);
            var names=new LinkedHashMap<String,String>();
            for(var m:targets)names.putIfAbsent(m.column.toLowerCase(Locale.ROOT),m.column);
            quoted.put(group.getKey(),table);
            proven.put(group.getKey(),nonNullColumns(c,table,names.values()));
        }
        var eligible=matches.stream().filter(m->proven.get(m.owner.getFullyQualifiedName()).contains(m.column)).toList();
        if(eligible.isEmpty())throw new IllegalArgumentException("无法确认基础列为 NOT NULL；COUNT(列) 与 COUNT(*) 可能不同。");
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
        return new OfflineSqlCandidate("countstar",candidate.toString(),"PENDING_VALIDATION",eligible.stream().map(Match::argument).toList(),
                List.of("只替换已确认 NOT NULL 且不受外连接补 NULL 影响的基础列；保持输出标签。表结构改变后须重新确认。"));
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
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("仅支持可绑定的直接 COUNT(列) 投影；多表须限定来源，不处理 DISTINCT 或无法区分的来源。");}
}
