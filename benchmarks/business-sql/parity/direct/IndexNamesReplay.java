package advisor.cli;

import advisor.core.IndexCandidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;

class IndexNamesReplay {
    public static void main(String[] args)throws Exception{
        boolean archived=args[0].equals("archive");
        String prefix=archived?"idx_":"x".repeat(62)+"_";
        String target=archived?"fixture.tasks":"example.ordinary";
        var candidates=archived?List.of(new IndexCandidate(target,List.of("flag"),"","")):
            List.of(new IndexCandidate(target,List.of("a_b"),"",""),new IndexCandidate(target,List.of("a","b"),"",""));
        String quoted="`"+target.replace(".","`.`")+"`";
        var expected=new ArrayDeque<>(List.of("SHOW CREATE TABLE "+quoted,"SHOW INDEX FROM "+quoted));
        var c=SessionReplay.proxy(Connection.class,(obj,m,argv)->{
            if(!m.getName().equals("createStatement"))throw new AssertionError(m);
            return SessionReplay.proxy(Statement.class,(s,op,a)->{
                if(op.getName().equals("close"))return null;
                if(!op.getName().equals("executeQuery")||!expected.remove().equals(a[0]))throw new AssertionError(op);
                if(((String)a[0]).startsWith("SHOW CREATE"))
                    return SessionReplay.rows(new String[]{"Table","Create Table"},new String[]{"t","CREATE TABLE t(flag INT,a_b INT,a INT,b INT)"});
                String[] labels={"Key_name","Visible"};
                return archived?SessionReplay.rows(labels,new String[]{"idx_flag","YES"}):
                    SessionReplay.rows(labels,new String[]{("x".repeat(62)+"_a").toUpperCase(Locale.ROOT),"NO"},
                        new String[]{"x".repeat(62)+"_2","YES"});
            });
        });
        var item=new ObjectMapper().createObjectNode();
        WorkloadIndexAdvice.catalog(item,c,"example",candidates,prefix);
        if(!expected.isEmpty())throw new AssertionError(expected);
        System.out.println(item.path("catalogIndexAdvice"));
    }
}
