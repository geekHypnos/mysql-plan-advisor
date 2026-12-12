import advisor.core.*;
import com.fasterxml.jackson.databind.*;
import java.io.File;
import java.util.*;
public class ScreenReplay {
    public static void main(String[] args) throws Exception {
        var json=new ObjectMapper();var sdk=new MysqlAdvisor();
        for(var fixture:json.readTree(new File(args[0]))){
            var c=fixture.get("input");
            var options=new TraditionalPlan.Options(strings(c.get("Selects")),strings(c.get("Accesses")),
                    c.get("MaxRows").asLong(),c.get("MaxFiltered").asDouble());
            List<Finding> hits;
            if(c.has("Plan"))hits=sdk.parseExplain(c.get("Plan").toString()).reviewTableAccesses(options);
            else{
                StringBuilder t=new StringBuilder("table\tselect_type\ttype\tref\trows\tfiltered");
                for(var r:c.get("Rows"))t.append("\n").append(String.join("\t",r.get("TableName").asText(),
                        r.get("SelectType").asText(),r.get("AccessType").asText(),r.get("Ref").isEmpty()?"NULL":r.get("Ref").get(0).asText(),
                        r.get("Rows").asText(),r.get("Filtered").asText()));
                hits=sdk.inspectTraditionalPlan(t.toString(),options).findings();
            }
            System.out.println(json.writeValueAsString(hits));
        }
    }
    static Set<String> strings(JsonNode n){var s=new HashSet<String>();n.forEach(v->s.add(v.asText()));return s;}
}
