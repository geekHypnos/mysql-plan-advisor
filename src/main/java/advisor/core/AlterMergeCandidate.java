package advisor.core;

import java.util.List;

/** Offline DDL suggestion, never eligible for SDK execution. */
public record AlterMergeCandidate(String candidateSql,String status,List<String> preconditions,List<Evidence> evidence){
    public AlterMergeCandidate(String sql,String status,List<String> preconditions){this(sql,status,preconditions,List.of());}
    public AlterMergeCandidate {preconditions=List.copyOf(preconditions);evidence=List.copyOf(evidence);}
}
