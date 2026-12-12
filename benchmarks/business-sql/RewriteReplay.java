import advisor.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;

// Benchmark-only source launcher. No driver, socket, URL, or SQL execution.
// A pinned ordered-column fixture can answer only identity and zero-row projection lookups.
class RewriteReplay {
    record Input(List<String> statements,List<String> rules,Map<String,List<String>> columns,boolean probeMissing){}
    record Answer(String result,List<String> sql,String status,String reason){}
    static <T>T proxy(Class<T> type,InvocationHandler handler){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},handler));
    }
    static final class Catalog {
        final Map<String,List<String>> tables=new HashMap<>();
        boolean missing;
        Catalog(Map<String,List<String>> upstream){
            upstream.forEach((name,cols)->{
                String[] parts=name.split("\\.");
                if(parts.length!=2 || !parts[0].equals("sakila") ||
                        !parts[1].matches("[a-zA-Z_][a-zA-Z0-9_]*"))throw new IllegalArgumentException("unexpected fixture schema");
                String table="`"+parts[1]+"`";tables.put(table,cols);tables.put("`sakila`."+table,cols);
            });
        }
        Connection connection(){
            return proxy(Connection.class,(o,m,a)->{
                if(!m.getName().equals("createStatement"))throw new AssertionError("unexpected connection method "+m.getName());
                return proxy(Statement.class,(st,method,args)->{
                    if(method.getName().equals("close"))return null;
                    if(!method.getName().equals("executeQuery"))throw new AssertionError("unexpected statement method");
                    String query=(String)args[0];
                    if(tables.isEmpty() && !query.matches("SHOW CREATE TABLE `[A-Za-z_][A-Za-z0-9_]*`(?:\\.`[A-Za-z_][A-Za-z0-9_]*`)?"))
                        throw new AssertionError("unexpected lookup before table identity check");
                    // Exact finite query set. Unknown target = missing fixture, never a fabricated fact.
                    for(var entry:tables.entrySet()){
                        String t=entry.getKey();var cols=entry.getValue();
                        boolean show=query.equals("SHOW CREATE TABLE "+t);
                        if(!show && !query.equals("SELECT * FROM "+t+" LIMIT 0"))continue;
                        return proxy(ResultSet.class,(rs,r,params)->switch(r.getName()){
                            case "close" -> null;
                            case "next" -> {if(!show)throw new AssertionError("row access");yield true;}
                            case "getString" -> {
                                if(!show || (int)params[0]!=2)throw new AssertionError("unexpected identity read");
                                // Identity marker only. No types, keys or uniqueness are known.
                                yield "CREATE TABLE "+t+" (...)";
                            }
                            case "getMetaData" -> proxy(ResultSetMetaData.class,(md,f,v)->switch(f.getName()){
                                case "getColumnCount" -> cols.size();
                                case "getColumnLabel" -> cols.get((int)v[0]-1);
                                default -> throw new AssertionError("unprovided projection fact "+f.getName());
                            });
                            default -> throw new AssertionError("unexpected result method");
                        });
                    }
                    missing=true;throw new SQLException("ordered-column fixture cannot answer this lookup");
                });
            });
        }
    }
    static Answer run(Input i){
        var sdk=new MysqlAdvisor();
        try{
            if(i.rules.equals(List.of("MERGE_BATCH"))){
                String batch=String.join("\n",i.statements.stream().map(s->s.stripTrailing().endsWith(";")?s:s+";").toList());
                var results=sdk.mergeAlterByTable(batch,true);
                return new Answer("CANDIDATE",results.stream().map(AlterMergeCandidate::candidateSql).toList(),
                        results.getFirst().status(),"assumed independent target tables");
            }
            var rules=EnumSet.noneOf(StatementRewriteSequence.Rule.class);
            i.rules.forEach(r->rules.add(StatementRewriteSequence.Rule.valueOf(r)));
            var catalog=new Catalog(i.columns);
            var seq=i.columns.isEmpty() && !i.probeMissing?sdk.rewriteStatement(i.statements.getFirst(),rules):
                    sdk.rewriteStatement(catalog.connection(),i.statements.getFirst(),rules);
            var result=seq.outcome();
            String reason=String.join(" | ",seq.steps().stream().filter(s->s.candidate().isEmpty()).map(s->s.rule()+": "+s.reason()).toList());
            return new Answer(catalog.missing?"MISSING_FIXTURE_FACTS":result.isEmpty()?"NO_CANDIDATE":"CANDIDATE",
                    result.stream().map(StatementRewriteSequence.Outcome::sql).toList(),
                    result.map(StatementRewriteSequence.Outcome::status).orElse(""),reason);
        }catch(IllegalArgumentException refused){return new Answer("REFUSED_INPUT",List.of(),"",Objects.toString(refused.getMessage(),""));}
    }
    public static void main(String[] args)throws Exception{
        var json=new ObjectMapper();var in=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        var out=new PrintWriter(System.out,true,StandardCharsets.UTF_8);
        for(String row;(row=in.readLine())!=null;){
            Input input=json.readValue(row,Input.class);
            Answer answer;
            try{answer=run(input);}catch(RuntimeException error){answer=new Answer("ERROR",List.of(),"",error.getClass().getSimpleName());}
            out.println(json.writeValueAsString(answer));
        }
    }
}
