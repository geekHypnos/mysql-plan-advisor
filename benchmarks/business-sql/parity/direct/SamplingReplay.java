package advisor.cli;

import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;

class SamplingReplay {
    static final ObjectMapper JSON=new ObjectMapper();
    static void scenario(String table,boolean fixed,int rowCount,double threshold)throws Exception{
        boolean rank=table.equals("ranked"),notNull=Set.of("ipk","iuk").contains(table);
        String key=switch(table){
            case "ipk"->", PRIMARY KEY(k)";case "iuk","inul"->", UNIQUE KEY uk(k)";
            case "ipair"->", UNIQUE KEY uk(k,z)";case "ranked"->"";default->throw new AssertionError();
        };
        String ddl="CREATE TABLE "+table+" (k int"+(notNull?" NOT NULL":"")+", z int"+key+") ENGINE=InnoDB";
        String sql="SELECT * FROM "+table+" WHERE "+(rank?"z=1 AND k=2":"k=1");
        String aggregate="SELECT /*+ MAX_EXECUTION_TIME(1000) */ COUNT(*), COUNT(DISTINCT `k`)"+
            (rank?", COUNT(DISTINCT `z`)":"")+" FROM (SELECT `k`"+(rank?", `z`":"")+" FROM `"+table+"` LIMIT 5) AS sample_rows";
        int[] submissions={0};
        var conn=SessionReplay.proxy(Connection.class,(obj,op,args)->{
            String prepared=switch(op.getName()){
                case "prepareStatement"->(String)args[0];case "createStatement"->null;default->throw new AssertionError(op);
            };
            var binds=new HashMap<Integer,String>();
            return SessionReplay.proxy(PreparedStatement.class,(stmt,m,a)->{
                switch(m.getName()){
                    case "close":return null;
                    case "setString":binds.put((int)a[0],(String)a[1]);return null;
                    case "setQueryTimeout":if(!a[0].equals(2))throw new AssertionError();return null;
                    case "executeQuery":break;
                    default:throw new AssertionError(m);
                }
                if(prepared==null){
                    if(a[0].equals("SHOW CREATE TABLE `"+table+"`"))return SessionReplay.rows(new String[]{"table","definition"},new String[]{table,ddl});
                    if(!a[0].equals(aggregate))throw new AssertionError(a[0]);
                    submissions[0]++;
                    if(rank)return SessionReplay.rows(new String[]{"rows","k","z"},new String[]{""+rowCount,rowCount==0?"0":"3",rowCount==0?"0":"1"});
                    return SessionReplay.rows(new String[]{"rows","k"},new String[]{""+rowCount,"2"});
                }
                if(binds.size()!=4 || binds.get(1)!=null || binds.get(3)!=null || !table.equals(binds.get(2)) || !table.equals(binds.get(4)))throw new AssertionError(binds);
                if(prepared.startsWith("SELECT index_name,column_name,sub_part,collation FROM information_schema.statistics")){
                    String[] labels={"key","col","sub","dir"};
                    if(rank)return SessionReplay.rows(labels);
                    String[] k={table.equals("ipk")?"PRIMARY":"uk","k",null,"A"};
                    if(!table.equals("ipair"))return SessionReplay.rows(labels,k);
                    // CachedRowSet inserts before the previous row.
                    return SessionReplay.rows(labels,new String[]{"uk","z",null,"A"},k);
                }
                if(!prepared.startsWith("SELECT column_name,data_type,is_nullable,") || !prepared.contains(" FROM information_schema.columns c WHERE "))throw new AssertionError(prepared);
                var labels=new String[14];Arrays.setAll(labels,i->"c"+i);
                var k=new String[14];k[12]="Dynamic";k[13]="16384";k[0]="k";k[1]="int";k[2]=notNull?"NO":"YES";
                var z=k.clone();z[0]="z";z[2]="YES";return SessionReplay.rows(labels,k,z);
            });
        });
        var r=new MysqlAdvisor().sampleOnIsolatedSnapshot(conn,sql,false,AnalyzeOptions.DEFAULT,4,threshold,fixed);
        var out=WorkloadSampling.summary(r,4,threshold);
        out.put("table",table).put("fixed",fixed).put("observedRequests",submissions[0]).put("fixtureRows",rowCount);
        out.set("columns",JSON.valueToTree(r.indexCandidates().stream().map(IndexCandidate::columns).toList()));
        System.out.println(out);
    }
    public static void main(String[] args)throws Exception{
        for(String t:List.of("ipk","iuk","inul","ipair"))for(boolean fixed:List.of(false,true))scenario(t,fixed,4,0);
        for(double threshold:List.of(25d,25.01d,75d,75.01d))scenario("ranked",false,4,threshold);
        for(int count:List.of(0,5))scenario("ranked",false,count,100);
    }
}
