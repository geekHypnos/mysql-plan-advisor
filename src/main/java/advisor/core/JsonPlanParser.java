package advisor.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import static advisor.core.ExplainPlan.Operator.*;

// MySQL 8.0 JSON format v1. Only descend through known structural fields:
// cost_info or other extension objects are not execution-plan children.
final class JsonPlanParser {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final Map<String,ExplainPlan.Operator> OPERATORS = Map.ofEntries(
        Map.entry("query_block",QUERY_BLOCK), Map.entry("table",TABLE), Map.entry("nested_loop",NESTED_LOOP),
        Map.entry("ordering_operation",ORDERING), Map.entry("grouping_operation",GROUPING),
        Map.entry("duplicates_removal",DUPLICATES_REMOVAL), Map.entry("materialized_from_subquery",MATERIALIZATION),
        Map.entry("attached_subqueries",ATTACHED_SUBQUERIES), Map.entry("select_list_subqueries",SELECT_LIST_SUBQUERIES),
        Map.entry("query_specifications",SUBQUERY), Map.entry("union_result",UNION),
        Map.entry("group_by_subqueries",GROUP_BY_SUBQUERIES), Map.entry("order_by_subqueries",ORDER_BY_SUBQUERIES),
        Map.entry("having_subqueries",HAVING_SUBQUERIES), Map.entry("optimized_away_subqueries",OPTIMIZED_AWAY_SUBQUERIES),
        Map.entry("update_value_subqueries",UPDATE_VALUE_SUBQUERIES), Map.entry("buffer_result",BUFFER_RESULT));
    static ExplainPlan parse(String json) {
        return parse(json,null);
    }
    // A non-null collector opts into comparison: preserve opaque branches rather
    // than treating the projected tree as proof that all operations were seen.
    static ExplainPlan parse(String json,List<String> opaque) {
        return fromDocument(document(json),opaque);
    }
    static JsonNode document(String json){
        try{return JSON.readTree(json);}
        catch(JsonProcessingException ex){throw new IllegalArgumentException("Invalid EXPLAIN JSON",ex);}
    }
    static ExplainPlan fromDocument(JsonNode doc,List<String> opaque){
        if(doc==null || !doc.has("query_block")) throw invalid("query_block");
        if(opaque!=null)doc.fields().forEachRemaining(f->{
            if(!f.getKey().equals("query_block") && f.getValue().isContainerNode()) opaque.add("/"+f.getKey());
        });
        return new ExplainPlan(node(doc.get("query_block"),"root",QUERY_BLOCK,opaque));
    }
    private static ExplainPlan.Node node(JsonNode body,String path,ExplainPlan.Operator op,List<String> opaque) {
        int before=opaque==null?0:opaque.size();
        var kids=new ArrayList<ExplainPlan.Node>();
        switch(op) {
            case NESTED_LOOP, ATTACHED_SUBQUERIES, SELECT_LIST_SUBQUERIES, SUBQUERY, GROUP_BY_SUBQUERIES,
                    ORDER_BY_SUBQUERIES, HAVING_SUBQUERIES, OPTIMIZED_AWAY_SUBQUERIES, UPDATE_VALUE_SUBQUERIES -> {
                if(!body.isArray() || body.isEmpty()) throw invalid(path);
                for(int i=0;i<body.size();i++) {
                    var entryPath=path+"["+i+"]";
                    if(children(body.get(i),entryPath,kids,opaque)==0) throw invalid(entryPath);
                }
            }
            default -> children(body,path,kids,opaque);
        }
        var table=text(body,"table_name",path);
        var message=text(body,"message",path);
        if(kids.isEmpty() && message.isEmpty() && !(op==TABLE && table.isPresent()) && (opaque==null || opaque.size()==before))
            throw invalid(path);
        return new ExplainPlan.Node(path,op,table,text(body,"access_type",path),strings(body,"possible_keys",path),text(body,"key",path),
            rows(body,path),filtered(body,path),flag(body,"using_filesort",path),
            flag(body,"using_temporary_table",path),message,kids,text(body,"key_length",path),
            strings(body,"ref",path),strings(body,"partitions",path));
    }
    private static List<String> strings(JsonNode body,String field,String path){
        if(!body.hasNonNull(field))return List.of();
        var values=body.get(field);
        if(!values.isArray())throw invalid(path+"/"+field);
        var result=new ArrayList<String>();
        for(var value:values){
            if(!value.isTextual())throw invalid(path+"/"+field+"["+result.size()+"]");
            result.add(value.textValue());
        }
        return result;
    }
    private static final Set<String> METADATA=Set.of("cost_info","used_columns","used_key_parts","possible_keys","ref","partitions");
    /** A coverage shortcut requires one unambiguous path, including no opaque siblings. */
    static boolean onlyChild(JsonNode parent,String expected){
        if(expected!=null && !parent.path(expected).isObject())return false;
        for(var it=parent.fields();it.hasNext();){
            var field=it.next();
            if(field.getValue().isContainerNode() && !field.getKey().equals(expected) && !METADATA.contains(field.getKey()))return false;
        }
        return true;
    }
    private static int children(JsonNode obj,String path,List<ExplainPlan.Node> out,List<String> opaque) {
        if(!obj.isObject()) throw invalid(path);
        int before=out.size(), unknown=opaque==null?0:opaque.size();
        obj.fields().forEachRemaining(f -> {
            var op=OPERATORS.get(f.getKey());
            if(op!=null) out.add(node(f.getValue(),path+"/"+f.getKey(),op,opaque));
            else if(opaque!=null && f.getValue().isContainerNode() && !METADATA.contains(f.getKey())) opaque.add(path+"/"+f.getKey());
        });
        return out.size()-before+(opaque==null?0:opaque.size()-unknown);
    }
    private static Optional<String> text(JsonNode n,String k,String p) {
        if(!n.hasNonNull(k))return Optional.empty();
        if(!n.get(k).isTextual())throw invalid(p+"/"+k);
        return Optional.of(n.get(k).textValue());
    }
    private static Optional<Boolean> flag(JsonNode n,String k,String p) {
        if(!n.hasNonNull(k))return Optional.empty();
        if(!n.get(k).isBoolean())throw invalid(p+"/"+k);
        return Optional.of(n.get(k).booleanValue());
    }
    private static Optional<Long> rows(JsonNode n,String p) {
        var v=n.get("rows_examined_per_scan");
        if(v==null || v.isNull())return Optional.empty();
        if(!v.isIntegralNumber() || !v.canConvertToLong() || v.longValue()<0)throw invalid(p+"/rows_examined_per_scan");
        return Optional.of(v.longValue());
    }
    private static Optional<Double> filtered(JsonNode n,String p) {
        var v=n.get("filtered");
        if(v==null || v.isNull())return Optional.empty();
        return Optional.of(percent(v.asText(),p+"/filtered").doubleValue());
    }
    static java.math.BigDecimal percent(String value,String path){
        try {
            var pct=new java.math.BigDecimal(value);
            if(pct.signum()<0 || pct.compareTo(java.math.BigDecimal.valueOf(100))>0)throw invalid(path);
            return pct;
        } catch(NumberFormatException ex){throw invalid(path);}
    }
    private static IllegalArgumentException invalid(String path) {
        return new IllegalArgumentException("Invalid or unsupported EXPLAIN node: "+path);
    }
}
