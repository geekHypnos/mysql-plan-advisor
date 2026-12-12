package advisor.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import static advisor.cli.SlowLogCommand.JSON;

/** Export only numeric measurements, stable codes and evidence coordinates, never snippets or arbitrary subtrees. */
final class ReportView {
    private static void numbers(ObjectNode out,JsonNode in,String... keys){
        for(String k:keys)if(in.path(k).isNumber())out.set(k,in.path(k));
    }
    private static String code(JsonNode v){
        String s=v.asText("");return s.matches("[A-Z][A-Z0-9_.]{0,79}")?s:"UNKNOWN";
    }
    private static void measured(ObjectNode view,JsonNode side){
        numbers(view,side,"rowsExaminedMedian","serverMsMedian");
        if(side.path("equalResults").isBoolean())view.put("equalResults",side.path("equalResults").asBoolean());
    }
    static ObjectNode project(JsonNode data){
        if(!data.path("items").isArray()||data.path("items").size()>100)throw new IllegalArgumentException();
        var doc=JSON.createObjectNode();
        var list=doc.putArray("items");
        for(var item:data.get("items")){
            String checksum=item.path("checksum").asText();
            if(!checksum.matches("[A-F0-9]{1,64}"))throw new IllegalArgumentException();
            var to=list.addObject().put("checksum",checksum);
            numbers(to,item,"rank","calls","totalSeconds","meanMs","sharePct");
            var findings=to.putArray("findings");
            for(var f:item.path("findings")){
                var points=findings.addObject().put("code",code(f.path("code"))).putArray("locations");
                for(var loc:f.path("locations")){
                    var point=points.addObject();
                    String path=loc.path("path").asText();
                    if(path.matches("root(?:/[a-z_0-9]+(?:\\[[0-9]+\\])?)*"))point.put("path",path);
                    numbers(point,loc.path("span"),"start","end");
                }
            }
            var opt=item.path("optimization");
            to.put("status",code(opt.at("/decision/status"))).put("reasonCode",code(opt.at("/decision/reasonCode")));
            if(!opt.has("decision"))to.put("status",code(item.at("/diagnosis/reasonCode")));
            measured(to.putObject("baseline"),opt.path("baseline"));
            var candidates=to.putArray("candidates");
            for(var c:opt.path("candidates"))measured(candidates.addObject().put("id",code(c.path("id"))),c);
            if(opt.at("/decision/winner").isTextual())to.put("winner",code(opt.at("/decision/winner")));
        }
        return doc;
    }
}
