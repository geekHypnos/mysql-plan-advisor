import advisor.core.*;
import java.nio.file.*;
import java.util.stream.Collectors;
class Review {
    public static void main(String[] args) throws Exception {
        var sdk=new MysqlAdvisor();
        System.out.println("id,status,rule_codes");
        try(var files=Files.list(Path.of(args[0]))){
            for(var f:files.filter(p->p.toString().endsWith(".sql")).sorted().toList()){
                String result;
                String sql=Files.readString(f);
                try{
                    var hits=sdk.reviewSql(sql);
                    result=(hits.isEmpty()?"NO_FINDING":"FINDING")+","+hits.stream().map(Finding::code).distinct().sorted().collect(Collectors.joining("|"));
                }catch(IllegalArgumentException unsupported){result="REJECTED,";}
                System.out.println(f.getFileName().toString().replace(".sql","")+","+result);
            }
        }
    }
}
