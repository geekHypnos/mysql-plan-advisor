package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.Join;

/** Read the server's row type instead of reimplementing MySQL's common-column
 * ordering, RIGHT JOIN normalization, and invisible-column semantics. */
final class MergedStarProjection {
    static List<String> read(Connection c,List<Table> tables,List<Join> joins,Map<String,String> confirmed)throws SQLException{
        var used=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var physical=new HashMap<String,List<Table>>();
        for(var t:tables){
            used.add(t.getName());physical.computeIfAbsent(t.getName(),k->new ArrayList<>()).add(t);
        }
        var synthetic=new HashMap<String,Table>();
        var probe=new StringBuilder("SELECT * FROM ");
        for(int i=0,n=1;i<tables.size();i++){
            var t=tables.get(i);
            String alias;do{alias="_s"+n++;}while(!used.add(alias));
            synthetic.put(alias,t);
            Join j=i==0?null:joins.get(i-1);
            if(j!=null)probe.append(operator(j));
            probe.append(VisibleColumns.quotedName(t.getFullyQualifiedName().split("\\."))).append(" AS ").append(VisibleColumns.quote(alias));
            if(j!=null){
                var using=SelectGuard.list(j.getUsingColumns());
                if(!using.isEmpty()){
                    var names=new StringJoiner(", "," USING (",")");
                    for(var col:using){
                        names.add(VisibleColumns.quote(col.getColumnName()));
                    }
                    probe.append(names);
                }else if(!j.getOnExpressions().isEmpty())probe.append(" ON 1=1");
            }
        }
        for(var t:tables)confirmed.computeIfAbsent(t.getFullyQualifiedName(),k->VisibleColumns.persistentName(c,t));
        try(var st=c.createStatement();var rs=st.executeQuery(probe.append(" LIMIT 0").toString())){
            var md=rs.getMetaData();
            var result=new ArrayList<String>();
            for(int i=1,n=md.getColumnCount();i<=n;i++){
                // Connector/J's JDBC getTableName may return the original table
                // instead of its alias. The protocol field retains the actual join side.
                String origin=md instanceof com.mysql.cj.jdbc.result.ResultSetMetaData mysql
                        ?mysql.getFields()[i-1].getTableName():md.getTableName(i);
                Table owner=synthetic.get(origin);
                if(owner==null){
                    var choices=physical.get(origin);
                    if(choices==null || choices.size()!=1)throw new IllegalArgumentException("无法唯一确认合并投影的来源表。");
                    owner=choices.getFirst();
                }
                result.add(StarExpansion.qualifier(owner)+"."+VisibleColumns.quote(md.getColumnLabel(i)));
            }
            if(result.isEmpty())throw new IllegalArgumentException("无法确认合并投影的可见列。");
            return result;
        }
    }
    static void validate(Join j){
        operator(j);
        var unique=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for(var col:SelectGuard.list(j.getUsingColumns()))
            if(!unique.add(col.getColumnName()))throw new IllegalArgumentException("USING 列重复。");
    }
    private static String operator(Join j){
        boolean using=!SelectGuard.list(j.getUsingColumns()).isEmpty(),on=!j.getOnExpressions().isEmpty();
        if(j.isNatural() && (using || on) || using && on || j.isSimple() && (using || on) || j.getOnExpressions().size()>1)
            throw new IllegalArgumentException("不支持混合的 JOIN 条件。");
        if(j.isSimple())return ", ";
        return " "+(j.isNatural()?"NATURAL ":"")+(j.isLeft()?"LEFT ":j.isRight()?"RIGHT ":j.isInner()?"INNER ":j.isCross()?"CROSS ":"")+
                (j.isOuter()?"OUTER ":"")+"JOIN ";
    }
}
