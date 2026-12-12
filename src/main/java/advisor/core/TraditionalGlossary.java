package advisor.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Separate observed plan vocabulary from rule findings; an explanation is not evidence of slowness. */
final class TraditionalGlossary {
    private record Term(String field,String name,String meaning,boolean nativeOnly){}
    private static final Map<String,Map<String,Term>> TERMS=load();
    private static Map<String,Map<String,Term>> load(){
        var result=new HashMap<String,Map<String,Term>>();
        try(var reader=new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                TraditionalGlossary.class.getResourceAsStream("traditional-terms.tsv")),StandardCharsets.UTF_8))){
            for(String line;(line=reader.readLine())!=null;){
                if(line.isBlank() || line.startsWith("#"))continue;
                String[] c=line.split("\\t",-1);
                if((c.length!=3 && !(c.length==4 && c[3].equals("native"))) || c[2].isBlank() || result.computeIfAbsent(c[0],k->new HashMap<>())
                        .put(c[1],new Term(c[0],c[1],c[2],c.length==4))!=null)throw new IOException("Invalid EXPLAIN term");
            }
        }catch(IOException ex){throw new ExceptionInInitializerError(ex);}
        return result;
    }
    static List<TraditionalPlan.Explanation> describe(List<Map<String,String>> rows,TraditionalPlan.Options options){
        return describe(rows,options,false);
    }
    static List<TraditionalPlan.Explanation> describe(List<Map<String,String>> rows,TraditionalPlan.Options options,boolean fixed){
        var seen=new LinkedHashMap<Term,LinkedHashSet<String>>();
        for(int i=0;i<rows.size();i++){
            var row=rows.get(i);String path="rows["+i+"]";
            remember(seen,TERMS.get("select_type").get(row.get("select_type")),path);
            remember(seen,TERMS.get("type").get(row.get("type")),path);
            String extra=row.get("extra");
            if(extra==null)continue;
            if(!fixed){for(String part:parts(extra))remember(seen,extraTerm(part),path);continue;}
            for(var term:TERMS.get("extra").values()){
                if(term.nativeOnly || !extra.contains(term.name))continue;
                if(term.name.equals("Impossible WHERE") && extra.contains("Impossible WHERE noticed after reading const tables"))continue;
                if(term.name.equals("Using index") && extra.contains("Using index condition"))continue;
                remember(seen,term,path);
            }
        }
        var result=seen.entrySet().stream().filter(e->!fixed || !e.getKey().nativeOnly).map(entry->{
            var term=entry.getKey();
            boolean highlighted=switch(term.field){
                case "select_type" -> !fixed && options.selectTypes().contains(term.name);
                case "type" -> options.accessTypes().contains(term.name);
                default -> options.extraHighlights().contains(term.name);
            };
            return new TraditionalPlan.Explanation(term.field,term.name,term.meaning,highlighted,List.copyOf(entry.getValue()));
        });
        if(fixed)result=result.sorted(Comparator.comparingInt((TraditionalPlan.Explanation e)->switch(e.field()){
            case "select_type" -> 0;case "type" -> 1;default -> 2;
        }).thenComparing(TraditionalPlan.Explanation::highlighted).thenComparing(e->e.term()+"**:"));
        return result.toList();
    }
    private static void remember(Map<Term,LinkedHashSet<String>> seen,Term term,String path){
        if(term!=null)seen.computeIfAbsent(term,k->new LinkedHashSet<>()).add(path);
    }
    static List<TraditionalPlan.Explanation> describeAccesses(List<ExplainPlan.Node> nodes,Set<String> highlights){
        var seen=new LinkedHashMap<Term,LinkedHashSet<String>>();
        var access=TERMS.get("type");
        for(var node:nodes)node.accessType().ifPresent(name->remember(seen,access.get(name),node.path()));
        return seen.entrySet().stream().map(entry->{
            Term term=entry.getKey();
            return new TraditionalPlan.Explanation("access_type",term.name,term.meaning,
                    highlights.contains(term.name),List.copyOf(entry.getValue()));
        }).toList();
    }
    private static Term extraTerm(String text){
        var dict=TERMS.get("extra");
        var exact=dict.get(text);
        if(exact!=null)return exact;
        int param=text.indexOf('(');
        if(param>0 && text.endsWith(")"))return dict.get(text.substring(0,param).stripTrailing());
        if(text.equals("Index dive skipped due to FORCE INDEX"))return dict.get("Index dive skipped due to FORCE");
        if(text.matches("Scanned (?:[0-9]+|all) databases?"))return dict.get("Scanned");
        return null;
    }
    // A key or table name inside marker(arg;arg) must never be treated as another flag.
    private static List<String> parts(String text){
        var parts=new ArrayList<String>();
        int start=0,depth=0;char quote=0;
        for(int i=0;i<text.length();i++){
            char ch=text.charAt(i);
            if(quote!=0){
                if(ch==quote && i+1<text.length() && text.charAt(i+1)==ch)i++;
                else if(ch==quote)quote=0;
            }else if(depth>0 && (ch=='`' || ch=='\'' || ch=='"'))quote=ch;
            else if(ch=='(')depth++;
            else if(ch==')'){if(--depth<0)return parts;}
            else if(ch==';' && depth==0){parts.add(text.substring(start,i).strip());start=i+1;}
        }
        if(depth==0 && quote==0)parts.add(text.substring(start).strip());
        return parts;
    }
}
