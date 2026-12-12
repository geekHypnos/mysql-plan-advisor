package advisor.cli;
import advisor.core.*;
import com.fasterxml.jackson.databind.*;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import javax.sql.rowset.*;

// JDBC transcript only. Refuse any SQL not in the per-case list and forbid all connection setters.
public class SessionReplay {
    static final String EXPLAIN="EXPLAIN FORMAT=TRADITIONAL select id from t",WARN="SHOW WARNINGS",
            COST="SHOW SESSION STATUS WHERE Variable_name = 'Last_query_cost'";
    static CachedRowSet rows(String[] labels,String[]... data)throws SQLException{
        var md=new RowSetMetaDataImpl();md.setColumnCount(labels.length);
        for(int i=0;i<labels.length;i++){md.setColumnType(i+1,Types.VARCHAR);md.setColumnLabel(i+1,labels[i]);md.setColumnName(i+1,labels[i]);}
        var rs=RowSetProvider.newFactory().createCachedRowSet();rs.setMetaData(md);
        for(var row:data){rs.moveToInsertRow();for(int i=0;i<row.length;i++)rs.updateString(i+1,row[i]);rs.insertRow();rs.moveToCurrentRow();}
        rs.beforeFirst();return rs;
    }
    static <T>T proxy(Class<T> t,InvocationHandler h){
        return t.cast(Proxy.newProxyInstance(t.getClassLoader(),new Class<?>[]{t},h));
    }
    public static void main(String[] args)throws Exception{
        var json=new ObjectMapper();var sdk=new MysqlAdvisor();
        double archivedCost=Double.parseDouble(args[0]);String code=args[1];
        for(String mode:List.of("off","both","equal","empty","denied","timeout","zero","missing")){
            boolean w=Set.of("both","equal","empty","denied","timeout").contains(mode);
            boolean c=!Set.of("off","empty").contains(mode);
            var expected=new ArrayDeque<>(List.of(EXPLAIN));if(w)expected.add(WARN);if(c&&!mode.equals("timeout"))expected.add(COST);
            var conn=proxy(Connection.class,(obj,m,argv)->{
                if(!m.getName().equals("createStatement"))throw new AssertionError(m);
                return proxy(Statement.class,(s,op,a)->{
                    if(op.getName().equals("close"))return null;
                    if(!op.getName().equals("executeQuery")||!expected.remove().equals(a[0]))throw new AssertionError(op);
                    if(a[0].equals(EXPLAIN))return rows(new String[]{"table","type","select_type"},new String[]{"t","ref","SIMPLE"});
                    if(a[0].equals(WARN)){
                        if(mode.equals("denied"))throw new SQLException("private failure","42000",1142);
                        if(mode.equals("timeout"))throw new SQLTimeoutException();
                        var labels=new String[]{"Level","Code","Message"};
                        return mode.equals("empty")?rows(labels):rows(labels,new String[]{"Warning","1681","deprecated"},
                                new String[]{"Note",code,"PRIVATE_WARNING"});
                    }
                    var labels=new String[]{"Variable_name","Value"};
                    return mode.equals("missing")?rows(labels):rows(labels,new String[]{"Last_query_cost",mode.equals("zero")?"0":args[0]});
                });
            });
            try{
                var plan=sdk.explainTraditional(conn,"select id from t",TraditionalPlan.Options.DEFAULT,
                        new TraditionalPlan.Capture(w,c,mode.equals("equal")?archivedCost:0));
                var item=json.createObjectNode();WorkloadPlan.attach(item,plan,false);System.out.println(json.writeValueAsString(item));
            }catch(SQLTimeoutException ex){
                if(!mode.equals("timeout"))throw ex;
                System.out.println("{\"timeout\":true}");
            }
            if(!expected.isEmpty())throw new AssertionError("missing SQL "+expected);
        }
    }
}
