package advisor.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.regex.*;

/** Restricted to the synthetic Sakila fixture: reject unknown output rather than lose an action. */
final class RecursiveIndexComparison {
    record Result(String status,List<String> missing,List<String> extra,String reason){}
    private static void require(boolean value,String reason){if(!value)throw new IllegalArgumentException(reason);}
    private static final String ID="`[A-Za-z0-9_]+`";
    private static final Pattern TABLE=Pattern.compile("(?i)^ALTER\\s+TABLE\\s+(`sakila`\\."+ID+")\\s+");
    private static final String COL=ID+"(?:\\s*\\(\\d+\\))?";
    private static final Pattern ADD=Pattern.compile("(?i)ADD\\s+(?:INDEX|KEY)\\s+("+ID+")\\s*\\(("+COL+"(?:\\s*,\\s*"+COL+")*)\\)\\s*");
    static List<String> keys(String ddl){
        String text=ddl.strip().replaceFirst(";\\s*$","").stripTrailing();
        var t=TABLE.matcher(text);require(t.find(),"unsupported DDL target");
        int pos=t.end();var keys=new ArrayList<String>();
        while(true){
            var a=ADD.matcher(text).region(pos,text.length());require(a.lookingAt(),"unsupported index clause");
            keys.add(t.group(1)+" "+a.group(1)+" ("+a.group(2).replaceAll("\\s","")+")");
            pos=a.end();if(pos==text.length())return keys;
            require(text.charAt(pos++)==',',"unsupported DDL suffix");
            while(pos<text.length()&&Character.isWhitespace(text.charAt(pos)))pos++;
        }
    }
    static Result compare(JsonNode report,JsonNode stage){
        try{
            require(report.isObject()&&report.size()==1,"missing upstream query");
            var rules=report.elements().next();require(rules.isObject()&&!rules.isEmpty(),"missing upstream rules");
            var expected=new ArrayList<String>();var actual=new ArrayList<String>();
            rules.fields().forEachRemaining(e->{
                String id=e.getKey();require(id.equals(e.getValue().path("Item").asText())&&!id.startsWith("ERR."),"upstream error or malformed rule");
                if(id.startsWith("IDX."))expected.addAll(keys(e.getValue().path("Case").asText()));
            });
            String reason=stage.path("reasonCode").asText();
            require(Set.of("NO_CATALOG_CANDIDATE","CATALOG_CHECKED").contains(reason)&&stage.path("metadataWarningCount").asInt()==0
                    &&stage.path("tables").isArray(),"catalog not confirmed: "+reason);
            for(var t:stage.path("tables")){
                require(t.path("actions").isArray()&&!t.path("actions").isEmpty(),"missing catalog actions");
                for(var a:t.path("actions")){
                    require(a.path("executed").isBoolean()&&!a.path("executed").asBoolean()&&"ADD_INDEX".equals(a.path("type").asText())
                            &&"CATALOG_CHECKED".equals(a.path("reasonCode").asText()),"unconfirmed action");
                    actual.addAll(keys(a.path("ddlPreview").asText()));
                }
            }
            require(actual.isEmpty()==reason.equals("NO_CATALOG_CANDIDATE"),"catalog count conflicts with status");
            var missing=new ArrayList<String>();for(var k:expected)if(!actual.remove(k))missing.add(k);
            return new Result(missing.isEmpty()&&actual.isEmpty()?"MATCH":"MISMATCH",missing,actual,"");
        }catch(IllegalArgumentException e){return new Result("UNCOMPARABLE",List.of(),List.of(),e.getMessage());}
    }
}
