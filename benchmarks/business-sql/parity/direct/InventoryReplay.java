package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;

class InventoryReplay {
    static String[] part(String key,String col,int pos,String dir,boolean unique){
        return new String[]{key,col,""+pos,dir,unique?"0":"1",null,"BTREE","YES"};
    }
    static Connection dictionary(String fault,List<String> reads){
        var inventory=List.of("denied","fk_child","shadow","zz_overlap");
        return SessionReplay.proxy(Connection.class,(obj,op,args)->{
            if(op.getName().equals("prepareStatement")){
                String sql=(String)args[0];
                if(!sql.startsWith("SELECT table_name FROM information_schema.tables") || !sql.contains("table_type='BASE TABLE'") ||
                        !sql.endsWith("ORDER BY CAST(CONVERT(table_name USING utf8mb4) AS BINARY) LIMIT ?"))throw new AssertionError(sql);
                var binds=new TreeMap<Integer,Object>();
                return SessionReplay.proxy(PreparedStatement.class,(s,m,a)->switch(m.getName()){
                    case "setInt","setString"->{binds.put((int)a[0],a[1]);yield null;}
                    case "close"->null;
                    case "executeQuery"->{
                        boolean after=sql.contains(" AS BINARY)>");
                        if(!"fixture".equals(binds.get(1))||!"fixture".equals(binds.get(2))||
                            binds.size()!=(after?4:3)||!Integer.valueOf(3).equals(binds.get(after?4:3)))throw new AssertionError(binds);
                        String cursor=after?(String)binds.get(3):"";
                        var rows=new ArrayList<String[]>();inventory.stream().filter(t->t.compareTo(cursor)>0).limit(3).forEach(t->rows.add(new String[]{t}));
                        reads.add("list:"+cursor);Collections.reverse(rows);yield SessionReplay.rows(new String[]{"table_name"},rows.toArray(String[][]::new));
                    }
                    default->throw new AssertionError(m);
                });
            }
            if(!op.getName().equals("createStatement"))throw new AssertionError(op);
            return SessionReplay.proxy(Statement.class,(s,m,a)->{
                if(m.getName().equals("close"))return null;
                if(!m.getName().equals("executeQuery"))throw new AssertionError(m);
                String sql=(String)a[0];reads.add(sql);
                for(String t:inventory){
                    if(sql.equals("SHOW CREATE TABLE `fixture`.`"+t+"`")){
                        if(t.equals("zz_overlap") && fault.equals("changed"))return SessionReplay.rows(new String[]{"Table","Create Table"},new String[]{t,"CREATE TEMPORARY TABLE zz_overlap(a int)"});
                        if(t.equals("denied")){
                            if(fault.equals("timeout"))throw new SQLTimeoutException("private timeout");
                            throw new SQLException("private denial","42000",1142);
                        }
                        String ddl=(t.equals("shadow")?"CREATE TEMPORARY TABLE ":"CREATE TABLE ")+t+
                            "(a int,b int,c int"+(t.equals("fk_child")?",FOREIGN KEY (a) REFERENCES parent(a)":"")+")";
                        return SessionReplay.rows(new String[]{"Table","Create Table"},new String[]{t,ddl});
                    }
                    if(sql.equals("SHOW INDEX FROM `fixture`.`"+t+"`")){
                        if(!Set.of("fk_child","zz_overlap").contains(t))throw new AssertionError(sql);
                        var rows=new ArrayList<String[]>();
                        rows.add(part("idx_a","a",1,"A",false));rows.add(part("idx_ab","a",1,"A",false));rows.add(part("idx_ab","b",2,"D",false));
                        if(t.equals("zz_overlap")){
                            rows.add(part("idx_copy","a",1,"A",false));rows.add(part("reverse","a",1,"D",false));
                            rows.add(part("PRIMARY","c",1,"A",true));rows.add(part("uq_b","b",1,"A",true));
                            rows.add(part("ca","c",1,"A",false));rows.add(part("ca","a",2,"A",false));
                            rows.add(part("ba","b",1,"A",false));rows.add(part("ba","a",2,"A",false));
                        }
                        return SessionReplay.rows(new String[]{"Key_name","Column_name","Seq_in_index","Collation","Non_unique","Sub_part","Index_type","Visible"},rows.toArray(String[][]::new));
                    }
                }
                throw new AssertionError(sql);
            });
        });
    }
    public static void main(String[] args)throws Exception{
        var sdk=new MysqlAdvisor();var reads=new ArrayList<String>();var c=dictionary("local",reads);
        var p1=sdk.reviewSchemaIndexes(c,"fixture",null,2);
        var p2=sdk.reviewSchemaIndexes(c,"fixture",p1.nextAfter(),2);
        var noReview=new WorkloadSchemaIndexes(2,null,null);
        var reviewed=new WorkloadSchemaIndexes(2,p1.nextAfter(),"zz_overlap:idx_a:idx_ab");
        var json=new ObjectMapper();var out=json.createObjectNode();var source=json.createObjectNode();var items=source.putArray("items");
        for(int i=0;i<3;i++)items.addObject();
        WorkloadIndexAdvice.catalog(items.addObject(),c,"fixture",List.of(new IndexCandidate("zz_overlap",List.of("a","c"),"","")),"idx_");
        out.set("first",noReview.describe(p1,c));var second=reviewed.describe(p2,c);
        WorkloadSchemaIndexes.attachProposals(second,p2,source);out.set("second",second);
        out.set("changed",reviewed.describe(p2,dictionary("changed",new ArrayList<>())));
        int before=reads.size();
        try{sdk.previewDropCoveredIndex(c,"fixture.fk_child","idx_a","idx_ab",false);throw new AssertionError("unreviewed dependency");}
        catch(IllegalArgumentException expected){if(reads.size()!=before)throw new AssertionError("unreviewed read");}
        var stopped=new ArrayList<String>();
        try{sdk.reviewSchemaIndexes(dictionary("timeout",stopped),"fixture",null,2);throw new AssertionError("timeout swallowed");}
        catch(SQLTimeoutException expected){if(!stopped.equals(List.of("list:","SHOW CREATE TABLE `fixture`.`denied`")))throw new AssertionError(stopped);}
        System.out.println(out);
    }
}
