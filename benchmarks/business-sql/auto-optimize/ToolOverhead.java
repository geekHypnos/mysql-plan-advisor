package advisor.core;

import advisor.cli.CountingJdbc;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;

/** Benchmark-only package access: use exactly the production offline parser. */
public class ToolOverhead {
    record Case(String id,String shape,String sql,String setup){}
    static final MysqlAdvisor advisor=new MysqlAdvisor();
    static volatile Object sink;
    static List<Finding> review(String sql){
        try{return advisor.reviewSql(sql);}
        catch(IllegalArgumentException unsupported){return null;}
    }
    static void sample(Case[] cases,int passes,Map<String,Long> timing,boolean ast){
        long[] times=new long[passes*cases.length];
        int i=0;
        long start=System.nanoTime();
        for(int p=0;p<passes;p++)for(var c:cases){
            long before=System.nanoTime();
            sink=ast?OfflineInput.single(c.sql):review(c.sql);
            times[i++]=System.nanoTime()-before;
        }
        long elapsed=System.nanoTime()-start;
        if(!ast)timing.put("batchNs",elapsed/passes);
        Arrays.sort(times);
        for(int pct:List.of(50,95))
            timing.put((ast?"ast":"review")+"P"+pct+"Ns",times[(i*pct+99)/100-1]);
    }
    public static void main(String[] args)throws Exception{
        var json=new ObjectMapper();
        var cases=json.readValue(Files.readString(Path.of(args[0])),Case[].class);
        var result=new TreeMap<String,Object>();
        if(args[1].equals("coverage")){
            for(var c:cases){
                var findings=review(c.sql);
                var data=new CountingJdbc(c.setup).run(c.shape,c.sql,c.id);
                data.put("diagnosed",findings!=null);
                data.put("codes",findings==null?List.of():findings.stream().map(Finding::code).sorted().toList());
                result.put(c.id,data);
            }
        }else{
            var timing=new TreeMap<String,Long>();
            for(String passes:Arrays.copyOfRange(args,1,args.length)){
                sample(cases,Integer.parseInt(passes),timing,true);
                sample(cases,Integer.parseInt(passes),timing,false);
            }
            result.putAll(timing);
        }
        System.out.println(json.writeValueAsString(result));
    }
}
