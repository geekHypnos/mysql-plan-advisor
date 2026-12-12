package advisor.core;

import java.sql.*;
import java.util.*;

final class SchemaIndexReview {
    private static final String ORDER_KEY="CAST(CONVERT(table_name USING utf8mb4) AS BINARY)";
    private static final String PARAM_KEY="CAST(CONVERT(? USING utf8mb4) AS BINARY)";
    static SchemaIndexPage page(Connection c,String schema,String after,int limit)throws SQLException{
        if(limit<1 || limit>32 || schema!=null && !MetadataReader.validName(schema) || after!=null && !MetadataReader.validName(after))
            throw new IllegalArgumentException("Expected MySQL names and a page size of 1..32");
        if(schema==null){
            try(var s=c.createStatement();var r=s.executeQuery("SELECT DATABASE()")){
                if(!r.next() || !MetadataReader.validName(schema=r.getString(1)))throw new IllegalStateException("No current database; supply an explicit schema");
            }
        }
        // The first comparison narrows the dictionary scan. The binary comparison ensures that
        // even on a case-insensitive catalog we inspect only the requested spelling.
        String sql="SELECT table_name FROM information_schema.tables WHERE table_schema=? AND "+
                "CAST(CONVERT(table_schema USING utf8mb4) AS BINARY)="+PARAM_KEY+" AND table_type='BASE TABLE'"+
                (after==null?"":" AND "+ORDER_KEY+">"+PARAM_KEY)+" ORDER BY "+ORDER_KEY+" LIMIT ?";
        var names=new ArrayList<String>();
        try(var s=c.prepareStatement(sql)){
            s.setString(1,schema);s.setString(2,schema);int i=3;
            if(after!=null)s.setString(i++,after);
            s.setInt(i,limit+1);
            try(var r=s.executeQuery()){
                String prev=after;
                while(names.size()<=limit && r.next()){
                    String name=r.getString(1);
                    if(!MetadataReader.validName(name) || prev!=null && name.compareTo(prev)<=0)
                        throw new SQLException("Invalid or unordered table inventory");
                    names.add(name);prev=name;
                }
            }
        }
        // Close the listing cursor before opening SHOW on the same borrowed connection.
        boolean more=names.size()>limit;
        if(more)names.removeLast();
        var reports=new ArrayList<ExistingIndexReport>();
        for(String name:names)reports.add(ExistingIndexReview.inspectPageTable(c,schema,name));
        return new SchemaIndexPage(schema,reports,more?names.getLast():null,
                names.isEmpty()?List.of("本页没有可见基础表；不证明库为空或没有重复索引。"):List.of());
    }
}
