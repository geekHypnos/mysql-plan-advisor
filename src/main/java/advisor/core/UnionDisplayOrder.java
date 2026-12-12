package advisor.core;

import java.sql.*;
import java.util.*;

/** The fixed reference is order-dependent. Never infer order from the SQL or a Java map. */
final class UnionDisplayOrder {
    private UnionDisplayOrder(){}
    static Map<String,String> read(Connection c,Set<String> tables,Set<String> columns,
                                   Map<String,Map<String,String>> types)throws SQLException{
        if(tables.size()>32 || columns.isEmpty() || columns.size()>64 || !tables.equals(types.keySet()))return Map.of();
        var expected=new HashMap<String,Set<String>>();
        for(String name:columns){
            var owners=new HashSet<String>();
            for(String table:tables)if(types.get(table).containsKey(name))owners.add(table);
            if(owners.isEmpty())return Map.of();
            expected.put(name,owners);
        }
        if(expected.values().stream().noneMatch(s->s.size()>1))return Map.of();
        String sql="SELECT table_schema,table_name,column_name FROM information_schema.columns "+
                "WHERE table_schema=DATABASE() AND table_name IN ("+String.join(",",Collections.nCopies(tables.size(),"?"))+
                ") AND column_name IN ("+String.join(",",Collections.nCopies(columns.size(),"?"))+")";
        var last=new HashMap<String,String>();
        try(var statement=c.prepareStatement(sql)){
            String schema=c.getCatalog();
            if(schema==null || schema.isBlank())return Map.of();
            int i=1;
            for(var t:tables)statement.setString(i++,t);
            for(var col:columns)statement.setString(i++,col);
            try(var rows=statement.executeQuery()){
                while(rows.next()){
                    var table=rows.getString(2);var column=rows.getString(3);
                    var owners=expected.get(column);
                    if(!schema.equals(rows.getString(1)) || owners==null || !owners.remove(table))return Map.of();
                    last.put(column,table);
                }
            }
        }catch(SQLException e){
            TraditionalPlan.Capture.rethrowSessionFailure(e);
            if(e.getErrorCode()==1142 || e.getErrorCode()==1143)return Map.of();
            throw e;
        }
        return expected.values().stream().allMatch(Set::isEmpty)?last:Map.of();
    }
}
