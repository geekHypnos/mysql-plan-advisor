package advisor.cli;

import advisor.core.AutomaticShape;
import java.io.*;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;

/** Test-only deterministic single-row responder, not evidence of database performance or equivalence. */
public class CountingJdbc {
    private final String setup;
    private int requests;
    private String previous,template;
    public CountingJdbc(String setup){this.setup=setup;}

    public Map<String,Object> run(String family,String sql,String id)throws Exception{
        template=id;
        var result=new TreeMap<String,Object>();
        if(!setup.equals("no_metadata")){
            var output=new StringWriter();
            AutomaticComparison.single(sql,"jdbc:mysql://localhost/clone","reader",this::open,
                    new PrintWriter(output),Main.Format.json,null,AutomaticShape.Kind.valueOf(family));
            var item=WorkloadOnline.JSON.readTree(output.toString());
            String reason=item.at("/verification/reasonCode").asText();
            if(reason.equals("ONLINE_FAILURE"))throw new AssertionError(id);
            result.put("reason",reason);
            var rules=new TreeSet<String>();
            for(var option:item.at("/optimization/candidates"))
                for(var edit:option.path("edits"))rules.add(edit.required("rule").asText());
            result.put("rules",rules);
            result.put("measured",reason.equals("MEASURED"));
        }
        result.put("jdbcRequests",requests);
        return result;
    }
    private static <T>T proxy(Class<T> type,InvocationHandler handler){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler));
    }
    private Connection open(){
        return proxy(Connection.class,(o,m,a)->switch(m.getName()){
            case "createStatement","prepareStatement"->statement(a==null?null:(String)a[0]);
            case "close","abort"->null;
            default->throw new AssertionError(m);
        });
    }
    private Statement statement(String prepared){
        return proxy(PreparedStatement.class,(o,m,a)->switch(m.getName()){
            case "close","setQueryTimeout","setString","getWarnings"->null;
            case "execute"->{requests++;yield false;}
            case "executeQuery"->{requests++;yield query(prepared==null?(String)a[0]:prepared);}
            default->throw new AssertionError(m);
        });
    }
    private ResultSet query(String sql){
        if(sql.startsWith("SELECT DATABASE"))return row("clone","reader@%");
        if(sql.startsWith("SHOW GRANTS"))return row("GRANT SELECT ON fixture.* TO reader@%");
        if(sql.startsWith("SHOW CREATE TABLE")){
            String table=sql.split("`")[1];
            return row(table,"CREATE TABLE "+table+"(id INT NOT NULL,k INT,region_id INT,manager_id INT,state INT,created_at DATETIME,label VARCHAR(16),PRIMARY KEY(id)) ENGINE=InnoDB");
        }
        if(sql.startsWith("EXPLAIN"))return row("{\"query_block\":{\"table\":{\"table_name\":\"orders\",\"access_type\":\"ALL\"}}}");
        if(sql.contains("information_schema.columns")){
            var columns=new ArrayList<Object[]>();
            for(String name:List.of("id","k","region_id","manager_id","state","created_at","label")){
                Object[] column=new Object[14];
                column[0]=name;
                column[1]=switch(name){case "created_at"->"datetime";case "label"->"varchar";default->"int";};
                column[2]=name.equals("id")?"NO":"YES";
                columns.add(column);
            }
            return rows(columns);
        }
        if(sql.contains("information_schema.statistics"))return row("PRIMARY","id",null,"A");
        if(sql.startsWith("SELECT 1 FROM `"))return rows(List.of());
        if(sql.startsWith("SELECT COALESCE"))return row(10L);
        if(sql.startsWith("SELECT SQL_TEXT"))return row(previous,1L,setup.equals("no_counters")?null:1000000000L,11L);
        if(!sql.startsWith("SELECT "))throw new AssertionError("unsupported JDBC request");
        previous=sql;
        if(template.endsWith("/empty") || template.equals("extended/semi_null"))return rows(List.of());
        return rows(Collections.nCopies(template.equals("controls/overflow")?10001:1,new Object[]{new byte[]{1}}));
    }
    private static ResultSet row(Object... values){return rows(Collections.singletonList(values));}
    private static ResultSet rows(List<Object[]> data){
        int[] i={-1};
        return proxy(ResultSet.class,(o,m,a)->switch(m.getName()){
            case "next"->++i[0]<data.size();
            case "close","getWarnings"->null;
            case "getString","getLong","getObject","getBytes"->data.get(i[0])[(int)a[0]-1];
            case "getMetaData"->proxy(ResultSetMetaData.class,(x,n,b)->switch(n.getName()){
                case "getColumnCount","getColumnType","getPrecision","getScale"->1;
                case "getColumnLabel","getColumnTypeName"->"id";
                case "isSigned"->true;
                default->throw new AssertionError(n);
            });
            default->throw new AssertionError(m);
        });
    }
}
