package advisor.core;

import java.util.List;

public record RuntimeAnalysis(RuntimePlan plan,List<Finding> findings){
    public RuntimeAnalysis {findings=List.copyOf(findings);}
}
