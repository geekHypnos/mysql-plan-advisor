package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.schema.Table;

/** Ordered, quoted visible columns of the actual persistent table in this session. */
final class VisibleColumns {
    static String persistentName(Connection borrowed,Table t){
        String[] parts=t.getFullyQualifiedName().split("\\.");
        if(!MetadataReader.persistentTable(borrowed,parts))
            throw new IllegalArgumentException("无法确认当前会话的持久基础表。");
        return quotedName(parts);
    }
    static String quotedName(String[] parts){
        var table=new StringJoiner(".");
        for(String part:parts)table.add(quote(part));
        return table.toString();
    }
    static List<String> read(Connection borrowed,Table t) throws SQLException {
        return readResolved(borrowed,persistentName(borrowed,t));
    }
    static List<String> readResolved(Connection borrowed,String table) throws SQLException {
        var cols=new ArrayList<String>();
        var seen=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        try(var st=borrowed.createStatement();var rs=st.executeQuery("SELECT * FROM "+table+" LIMIT 0")){
            var md=rs.getMetaData();
            int count=md.getColumnCount();
            if(count<1)throw new IllegalArgumentException("无法确认可见列清单。");
            for(int i=1;i<=count;i++){
                String col=md.getColumnLabel(i);
                String quoted=quote(col);
                if(!seen.add(col))throw new IllegalArgumentException("无法确认可见列清单。");
                cols.add(quoted);
            }
        }
        return List.copyOf(cols);
    }
    static String quote(String id){return "`"+SelectGuard.id(id)+"`";}
}
