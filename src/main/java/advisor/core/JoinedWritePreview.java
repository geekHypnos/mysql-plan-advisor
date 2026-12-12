package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.schema.*;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.statement.update.Update;

/** Project the join result, never claim it is the set/count of physical rows written. */
final class JoinedWritePreview {
    /** Equivalent MySQL target-list spelling for JSqlParser 5.2. The read side starts
     * at exactly the same UTF-16 offset, so evidence still indexes the caller's SQL. */
    static String normalizeUsingDelete(String sql){
        if(sql==null || !sql.stripLeading().regionMatches(true,0,"DELETE",0,6))return sql;
        var lexer=net.sf.jsqlparser.parser.CCJSqlParserUtil.newParser(sql);
        if(!"DELETE".equalsIgnoreCase(lexer.getNextToken().image) ||
                !"FROM".equalsIgnoreCase(lexer.getNextToken().image))return sql;
        var targets=new StringJoiner(",");Token token;
        do{
            var name=lexer.getNextToken().image;
            if(!name.matches("[A-Za-z_][A-Za-z_0-9]*"))return sql;
            targets.add(name);token=lexer.getNextToken();
        }while(",".equals(token.image));
        if(!"USING".equalsIgnoreCase(token.image))return sql;
        int end=token.absoluteEnd-1;
        if(!SelectGuard.tokens(sql.substring(0,end)).equals(SelectGuard.tokens("DELETE FROM "+targets+" USING")))throw unsupported();
        String head="DELETE "+targets+" FROM";
        return head+" ".repeat(end-head.length())+sql.substring(end);
    }
    static String update(String sql,Update u,List<Evidence> evidence){
        var owners=owners(u.getTable(),u.getStartJoins());
        return source(sql,u.getTable(),u.getStartJoins(),"UPDATE",assignments(u,owners,true),u.getWhere(),evidence);
    }
    static String assignments(Update u,Set<String> owners,boolean joined){
        var assignments=new StringJoiner(", ");
        for(var s:u.getUpdateSets()){
            if(s.getColumns().size()!=1 || s.getValues().size()!=1)throw unsupported();
            var target=s.getColumns().getFirst();var value=s.getValues().getFirst();
            if(!local(target,owners,joined))throw unsupported();
            if(!(value instanceof StringValue || value instanceof LongValue || value instanceof NullValue ||
                    value instanceof JdbcParameter || value instanceof Column col && local(col,owners,joined)))throw unsupported();
            assignments.add(SelectGuard.expr(target)+"="+(value instanceof NullValue?"NULL":SelectGuard.expr(value)));
        }
        if(assignments.length()==0)throw unsupported();
        return assignments.toString();
    }
    private static boolean local(Column col,Set<String> owners,boolean joined){
        return col.getTable()==null?!joined:owners.contains(col.getTable().getFullyQualifiedName());
    }
    static String delete(String sql,Delete d,List<Evidence> evidence){
        return source(sql,d.getTable(),d.getJoins(),"DELETE "+targets(d,owners(d.getTable(),d.getJoins()))+" FROM",null,d.getWhere(),evidence);
    }
    static String targets(Delete d,Set<String> owners){
        var seen=new HashSet<String>();
        var targets=new StringJoiner(",");
        for(var t:d.getTables()){
            String name=t.getFullyQualifiedName();
            if(!owners.contains(name) || !seen.add(name))throw unsupported();
            targets.add(SelectGuard.id(name));
        }
        return targets.toString();
    }
    static Set<String> owners(Table base,List<Join> joins){
        var names=new HashSet<String>();var folded=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        names.add(QueryScope.visibleName(base));folded.add(QueryScope.visibleName(base));
        for(var j:joins){
            if(!(j.getRightItem() instanceof Table t) || !folded.add(QueryScope.visibleName(t)))throw unsupported();
            names.add(QueryScope.visibleName(t));
        }
        return names;
    }
    private static String source(String sql,Table base,List<Join> joins,String prefix,String assignments,Expression where,List<Evidence> evidence){
        var first=base.getASTNode().jjtGetFirstToken();int start=first.absoluteBegin-1,end=sql.stripTrailing().length();
        if(!SelectGuard.tokens(sql.substring(0,start)).equals(SelectGuard.tokens(prefix)))throw unsupported();
        Token set=null,filter=null;int depth=0;
        for(var t=first;t!=null && t.kind!=0;t=t.next){
            if(depth==0){
                if(";".equals(t.image)){end=t.absoluteBegin-1;break;}
                if("SET".equalsIgnoreCase(t.image))set=t;
                if("WHERE".equalsIgnoreCase(t.image))filter=t;
            }
            if("(".equals(t.image))depth++;else if(")".equals(t.image))depth--;
        }
        if((where==null)!=(filter==null) || (assignments==null)!=(set==null))throw unsupported();
        int boundary=filter==null?end:filter.absoluteBegin-1;
        if(set!=null && !SelectGuard.tokens(sql.substring(set.absoluteEnd-1,boundary)).equals(SelectGuard.tokens(assignments)))throw unsupported();
        String from=sql.substring(start,set==null?boundary:set.absoluteBegin-1).stripTrailing();
        evidence.add(Evidence.sql(new Evidence.Span(start,start+from.length()),"join_source",from,"sql"));
        // Vitess prints explicit INNER JOIN as JOIN. Keep evidence in original coordinates.
        var rendered=new StringBuilder(from);
        for(var join:joins.reversed()){
            if(!join.isInner() || join.getASTNode()==null)continue;
            Token inner=join.getASTNode().jjtGetFirstToken(), keyword=inner.next;
            if("INNER".equalsIgnoreCase(inner.image) && keyword!=null && "JOIN".equalsIgnoreCase(keyword.image)
                    && sql.substring(inner.absoluteEnd-1,keyword.absoluteBegin-1).isBlank())
                rendered.delete(inner.absoluteBegin-1-start,keyword.absoluteBegin-1-start);
        }
        if(filter==null)return "SELECT * FROM "+rendered;
        var span=ParsedQuery.extent(sql,where);
        if(!sql.substring(filter.absoluteEnd-1,span.start()).isBlank() || !sql.substring(span.end(),end).isBlank())throw unsupported();
        evidence.add(Evidence.sql(span,"where",sql.substring(span.start(),span.end()),"sql"));
        return "SELECT * FROM "+rendered+" "+sql.substring(boundary,span.end());
    }
    private static IllegalArgumentException unsupported(){return new IllegalArgumentException("无法确认多表写入的目标别名、赋值或读取范围，不生成预览。");}
}
