package advisor.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

// Test driver compiled against the actual packaged rule policy, not a copy of its logic.
public class ConflictReplay {
    public static void main(String[] ids) throws Exception {
        var json = new ObjectMapper();
        for (int mask=0;mask<(1<<ids.length);mask++) {
            ObjectNode item=json.createObjectNode();var findings=item.putArray("findings");
            for(int i=0;i<ids.length;i++) if((mask & (1<<i))!=0)
                findings.addObject().put("code",ids[i]).put("evidenceId",i);
            SoarRulePolicy.apply(item,List.of());
            var accounted=new HashSet<Integer>();var kept=new TreeSet<String>();
            for(var f:item.path("findings")){
                int i=f.path("evidenceId").asInt(-1);String code=f.path("code").asText();
                if(!accounted.add(i)||!code.equals(ids[i])||!kept.add(code))throw new AssertionError("invalid active evidence");
            }
            for(var s:item.path("suppressedFindings")){
                var f=s.path("finding");int i=f.path("evidenceId").asInt(-1);
                String code=f.path("code").asText(),reason=s.path("reason").asText();
                int trigger=Arrays.asList(ids).indexOf(reason);
                if(!accounted.add(i)||!code.equals(ids[i])||trigger<0||(mask&(1<<trigger))==0||code.equals(reason))
                    throw new AssertionError("invalid suppressed evidence");
            }
            if(accounted.size()!=Integer.bitCount(mask))throw new AssertionError("lost evidence");
            System.out.println(json.writeValueAsString(kept));
        }
    }
}
