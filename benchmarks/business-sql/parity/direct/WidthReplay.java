package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;

// Review the same filter against controlled dictionary rows. No sample or generated DDL may run.
class WidthReplay {
    static void run(String label,String format,String page,String type,int chars,int octets,int columns,int cap)throws Exception{
        run(label,format,page,type,chars,octets,cap,"SELECT * FROM t WHERE k='a'"+(columns==2?" AND z=2":""),new String[0][]);
    }
    static void run(String label,String format,String page,String type,int chars,int octets,int cap,String sql,String[][] keyRows)throws Exception{
        String table="t";
        var reads=new ArrayList<String>();
        var conn=SessionReplay.proxy(Connection.class,(obj,op,args)->{
            String prepared=switch(op.getName()){
                case "prepareStatement"->(String)args[0];case "createStatement"->null;default->throw new AssertionError(op);
            };
            var binds=new HashMap<Integer,String>();
            return SessionReplay.proxy(PreparedStatement.class,(stmt,m,a)->{
                switch(m.getName()){
                    case "close":return null;case "setString":binds.put((int)a[0],(String)a[1]);return null;
                    case "executeQuery":break;default:throw new AssertionError(m);
                }
                if(prepared==null){
                    if(!a[0].equals("SHOW CREATE TABLE `t`"))throw new AssertionError(a[0]);
                    reads.add("identity");return SessionReplay.rows(new String[]{"table","definition"},new String[]{table,"CREATE TABLE t (k "+type+", z int) ENGINE=InnoDB"});
                }
                if(binds.size()!=4 || binds.get(1)!=null || binds.get(3)!=null || !table.equals(binds.get(2)) || !table.equals(binds.get(4)))throw new AssertionError(binds);
                if(prepared.startsWith("SELECT index_name,column_name,sub_part,collation FROM information_schema.statistics")){
                    if(!prepared.contains("index_type='BTREE' AND is_visible='YES' ORDER BY index_name,seq_in_index"))throw new AssertionError(prepared);
                    reads.add("keys");
                    var entries=new ArrayList<String[]>();
                    for(var key:keyRows)if(key[4].equals("YES"))entries.add(Arrays.copyOf(key,4));
                    Collections.reverse(entries); // CachedRowSet inserts before previous.
                    return SessionReplay.rows(new String[]{"key","col","sub","dir"},entries.toArray(String[][]::new));
                }
                if(!prepared.startsWith("SELECT column_name,data_type,is_nullable,") || !prepared.contains("@@innodb_page_size") ||
                        !prepared.contains("BINARY t.table_schema=BINARY c.table_schema") || !prepared.contains("BINARY t.table_name=BINARY c.table_name") ||
                        !prepared.contains("t.engine='InnoDB'"))throw new AssertionError(prepared);
                reads.add("columns");
                var labels=new String[14];Arrays.setAll(labels,i->"c"+i);
                var k=new String[14];k[0]="k";k[1]=type;k[2]="YES";k[3]=""+chars;k[4]=""+octets;
                if(type.equals("text"))k[8]="4";k[12]=format;k[13]=page;
                var z=k.clone();z[0]="z";z[1]="int";return SessionReplay.rows(labels,k,z);
            });
        });
        var r=new MysqlAdvisor().reviewQueryIndexes(conn,sql,new AnalyzeOptions(1,10,99,4096,4096,cap));
        if(!reads.equals(List.of("identity","columns","keys")))throw new AssertionError(reads);
        var json=new ObjectMapper();var row=json.createObjectNode().put("case",label);
        var keys=row.putArray("candidates");
        for(var k:r.indexCandidates()){
            var n=keys.addObject();n.set("columns",json.valueToTree(k.columns()));n.set("prefix",json.valueToTree(k.prefixLengths()));
            n.put("unknownBudget",k.validation().contains("行格式或页大小未确认"));
        }
        System.out.println(row);
    }
    public static void main(String[] args)throws Exception{
        run("exact","Compact","16384","varbinary",767,767,1,3);
        run("over","Redundant","16384","varbinary",768,768,1,3);
        run("charUnits","Compact","16384","varchar",400,1600,1,3);
        run("dynamic","Dynamic","16384","varchar",400,1600,1,3);
        run("page8k","Compressed","8192","varchar",400,1600,1,3);
        run("page4k","Dynamic","4096","varchar",400,1600,1,3);
        run("fullComposite","Dynamic","16384","varbinary",700,700,2,2);
        run("oneColumn","Dynamic","16384","varbinary",700,700,2,1);
        run("text","Compact","16384","text",16383,65535,1,3);
        run("blob","Compact","16384","blob",65535,65535,1,3);
        run("json","Dynamic","16384","json",0,0,1,3);
        run("missing","",null,"varchar",400,1600,1,3);
    }
}
