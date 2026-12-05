import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;

// Benchmark-only source launcher. The inputs are upstream fixtures; there is no JDBC path.
class StaticReplay {
    record Fixture(String sql, Map<ReviewLimits.Limit,Integer> limits){}
    public static void main(String[] args) throws Exception {
        var json=new ObjectMapper();
        var sdk=new MysqlAdvisor();
        var in=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        for(String row;(row=in.readLine())!=null;){
            var fixture=json.readValue(row,Fixture.class);var sql=fixture.sql();
            var limits=new ReviewLimits(fixture.limits());
            String entry="unparsed";
            Map<String,?> answer;
            try{
                var parser=CCJSqlParserUtil.newParser(sql);
                String first=parser.getNextToken().image;
                boolean select=Set.of("SELECT","WITH","(").contains(first.toUpperCase(Locale.ROOT));
                if(Arrays.equals(args,new String[]{"--noenv"})){
                    boolean mutation=Set.of("UPDATE","DELETE","INSERT","REPLACE").contains(first.toUpperCase(Locale.ROOT));
                    if(!select && !mutation)answer=Map.of("entry","none","status","NOT_APPLICABLE","keys",List.of(),"spans",0);
                    else{
                        entry=select?"inspectIndexHints":"inspectMutationIndexHints";
                        var hints=select?sdk.inspectIndexHints(sql):sdk.inspectMutationIndexHints(sql);int spans=0;
                        for(var h:hints){
                            if(!"SCHEMA_UNVERIFIED".equals(h.status()) || h.evidence().isEmpty())throw new IllegalStateException("unlocated hint");
                            for(var e:h.evidence()){
                                if(!sql.substring(e.span().start(),e.span().end()).equals(e.value()))throw new IllegalStateException("bad span");
                                spans++;
                            }
                        }
                        answer=Map.of("entry",entry,"status",hints.isEmpty()?"NO_HINT":"HINT","keys",hints.stream().map(h->h.table()+"."+h.column()).toList(),"spans",spans);
                    }
                }else if(first.equalsIgnoreCase("USE") || first.equalsIgnoreCase("SHOW") &&
                        parser.getToken(1).image.equalsIgnoreCase("DATABASES")){
                    entry="reviewClientDelimiter";
                    answer=Map.of("entry",entry,"codes",sdk.reviewClientDelimiter(sql).stream().map(Finding::code).toList());
                }else{
                    entry=select?"reviewSql":"reviewMutationSql";
                    var hits=select?sdk.reviewSql(sql,limits):sdk.reviewMutationSql(sql,limits);
                    answer=Map.of("entry",entry,"codes",hits.stream().map(Finding::code).distinct().sorted().toList());
                }
            }catch(IllegalArgumentException unsupported){
                answer=Map.of("entry",entry,"status","UNSUPPORTED");
            }catch(RuntimeException unexpected){
                answer=Map.of("entry",entry,"status","ERROR","codes",List.of(unexpected.getClass().getSimpleName()));
            }
            System.out.println(json.writeValueAsString(answer));
        }
    }
}
