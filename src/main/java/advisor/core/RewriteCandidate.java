package advisor.core;
import java.util.List;

public record RewriteCandidate(String ruleCode,int blockId,Evidence.Span sourceSpan,String candidateSql,
                               String status,List<String> preconditions,List<String> validationSteps){
    public RewriteCandidate {
        preconditions=List.copyOf(preconditions);validationSteps=List.copyOf(validationSteps);
    }
}
