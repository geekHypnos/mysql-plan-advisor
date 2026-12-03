package advisor.core;

import java.util.*;

public record ExplainPlan(Node root) {
    /** Explain reported access modes, with paths into this JSON plan (not synthetic row numbers). */
    public List<TraditionalPlan.Explanation> explainAccessTypes(){
        return explainAccessTypes(TraditionalPlan.Options.DEFAULT.accessTypes());
    }
    public List<TraditionalPlan.Explanation> explainAccessTypes(Set<String> highlights){
        return TraditionalGlossary.describeAccesses(tableAccesses(),Set.copyOf(highlights));
    }
    /** SOAR-style per-access screening, independent of the default plan rules used by analyze. */
    public List<Finding> reviewTableAccesses(TraditionalPlan.Options options){
        return TraditionalPlanReader.reviewAccesses(tableAccesses(),Objects.requireNonNull(options));
    }
    /** Flat access view of the parsed JSON, not a reconstructed TRADITIONAL EXPLAIN. */
    public List<Node> tableAccesses(){
        var result=new ArrayList<Node>();
        var pending=new ArrayDeque<Node>();
        pending.push(root);
        while(!pending.isEmpty()){
            var node=pending.pop();
            if(node.operator()==Operator.TABLE && node.table().filter(t->!t.isBlank()).isPresent())result.add(node);
            for(var child:node.children().reversed())pending.push(child);
        }
        return List.copyOf(result);
    }
    public enum Operator {
        QUERY_BLOCK, TABLE, NESTED_LOOP, ORDERING, GROUPING, DUPLICATES_REMOVAL,
        MATERIALIZATION, ATTACHED_SUBQUERIES, SELECT_LIST_SUBQUERIES, SUBQUERY, UNION,
        GROUP_BY_SUBQUERIES, ORDER_BY_SUBQUERIES, HAVING_SUBQUERIES, OPTIMIZED_AWAY_SUBQUERIES,
        UPDATE_VALUE_SUBQUERIES, BUFFER_RESULT
    }
    public record Node(String path, Operator operator, Optional<String> table,
                       Optional<String> accessType, List<String> possibleKeys, Optional<String> chosenKey,
                       Optional<Long> estimatedRows, Optional<Double> filteredPercent,
                       Optional<Boolean> usingFilesort, Optional<Boolean> usingTemporaryTable,
                       Optional<String> message, List<Node> children, Optional<String> keyLength,
                       List<String> refs,List<String> partitions) {
        public Node(String path,Operator operator,Optional<String> table,Optional<String> accessType,
                    List<String> possibleKeys,Optional<String> chosenKey,Optional<Long> estimatedRows,
                    Optional<Double> filteredPercent,Optional<Boolean> usingFilesort,Optional<Boolean> usingTemporaryTable,
                    Optional<String> message,List<Node> children){
            this(path,operator,table,accessType,possibleKeys,chosenKey,estimatedRows,filteredPercent,usingFilesort,
                    usingTemporaryTable,message,children,Optional.empty(),List.of(),List.of());
        }
        public Node {
            possibleKeys = List.copyOf(possibleKeys);
            children = List.copyOf(children);
            refs=List.copyOf(refs);partitions=List.copyOf(partitions);
        }
        public List<Evidence> evidence() {
            var out = new ArrayList<Evidence>();
            add(out,"table_name",table,"name");
            add(out,"access_type",accessType,"enum");
            for (String key : possibleKeys) out.add(Evidence.plan(path,"possible_keys",key,"name"));
            add(out,"key",chosenKey,"name");
            add(out,"key_length",keyLength,"text");
            for(String ref:refs)out.add(Evidence.plan(path,"ref",ref,"text"));
            for(String partition:partitions)out.add(Evidence.plan(path,"partitions",partition,"name"));
            add(out,"rows_examined_per_scan",estimatedRows,"rows");
            add(out,"filtered",filteredPercent,"percent");
            add(out,"using_filesort",usingFilesort,"boolean");
            add(out,"using_temporary_table",usingTemporaryTable,"boolean");
            add(out,"message",message,"text");
            return List.copyOf(out);
        }
        private void add(List<Evidence> out,String metric,Optional<?> value,String unit) {
            value.ifPresent(v -> out.add(Evidence.plan(path,metric,v,unit)));
        }
    }
}
