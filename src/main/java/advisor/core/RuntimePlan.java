package advisor.core;

import java.util.List;
import java.util.Optional;

public record RuntimePlan(Node root) {
    public record Node(String path, String operation, Optional<Double> estimatedRowsPerLoop,
                       Optional<Double> firstRowMsPerLoop, Optional<Double> inclusiveMsPerLoop,
                       Optional<Double> actualRowsPerLoop, Optional<Long> loops, boolean neverExecuted,
                       List<Node> children) {
        public Node { children = List.copyOf(children); }
    }
}
