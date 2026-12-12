package advisor.cli;

import advisor.core.IndexCandidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;

// Feed proposals into the packaged workload formatter. Permit only two dictionary reads per table.
class IndexFormatReplay {
    public static void main(String[] targets)throws Exception{
        boolean escaped=Arrays.equals(targets,new String[]{"--escaped"});
        if(escaped)targets=new String[]{"租户.orders`old"};
        var candidates=new ArrayList<IndexCandidate>();
        for(int i=0;i<targets.length;i++)
            candidates.add(escaped?new IndexCandidate(targets[i],List.of("select","短`名"),"","",Map.of("短`名",12)):
                    new IndexCandidate(targets[i],List.of("k"+i,"tail"),"",""));
        var expected=new ArrayDeque<String>();
        for(String table:new TreeSet<>(List.of(targets))){
            String target="`"+table.replace("`","``").replace(".","`.`")+"`";
            expected.add("SHOW CREATE TABLE "+target);
            expected.add("SHOW INDEX FROM "+target);
        }
        var conn=SessionReplay.proxy(Connection.class,(obj,m,args)->{
            if(!m.getName().equals("createStatement"))throw new AssertionError(m);
            return SessionReplay.proxy(Statement.class,(s,op,a)->{
                if(op.getName().equals("close"))return null;
                if(!op.getName().equals("executeQuery")||!expected.remove().equals(a[0]))throw new AssertionError(op);
                return ((String)a[0]).startsWith("SHOW INDEX")?SessionReplay.rows(new String[]{"Key_name"}):
                    SessionReplay.rows(new String[]{"Table","Create Table"},escaped?new String[]{"orders`old","CREATE TABLE `orders``old` (`select` INT, `短``名` VARCHAR(60))"}:new String[]{"t","CREATE TABLE t(k0 INT,k1 INT,k2 INT,tail INT)"});
            });
        });
        var item=new ObjectMapper().createObjectNode();
        WorkloadIndexAdvice.catalog(item,conn,"default_db",candidates,"ix_");
        if(!expected.isEmpty())throw new AssertionError(expected);
        System.out.println(item);
    }
}
