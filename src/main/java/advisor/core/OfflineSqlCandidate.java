package advisor.core;

import java.util.List;

/** Source evidence refers to the original SQL, never the generated candidate. */
public record OfflineSqlCandidate(String ruleCode,String candidateSql,String status,
                                  List<Evidence> evidence,List<String> preconditions){
    public OfflineSqlCandidate{
        evidence=List.copyOf(evidence);
        preconditions=List.copyOf(preconditions);
    }
}
