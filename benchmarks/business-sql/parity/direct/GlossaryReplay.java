import advisor.core.*;
import com.fasterxml.jackson.databind.*;
import java.io.File;
import java.util.Set;

public class GlossaryReplay {
    public static void main(String[] args) throws Exception {
        var json=new ObjectMapper();var sdk=new MysqlAdvisor();
        var options=new TraditionalPlan.Options(Set.of("SIMPLE"),Set.of("ALL","ref"),0,0,Set.of("Using filesort","Using index"));
        String header="select_type\ttable\ttype\tExtra\tkey\tpossible_keys\tkey_len\tref";var t=new StringBuilder(header);
        for(var r:json.readTree(new File(args[0])).get("rows")){
            t.append("\n").append(String.join("\t",r.get("Select").asText(),"t",r.get("Access").asText(),
                r.get("Extra").asText(),"NULL","NULL","NULL","const"));
        }
        var plan=sdk.inspectTraditionalPlan(t.toString(),options).withFixedGlossary(options);
        System.out.println(json.writeValueAsString(plan));
    }
}
