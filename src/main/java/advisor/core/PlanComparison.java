package advisor.core;

import java.util.*;

/** Estimated fields only. Missing evidence means unreported, never zero or false. */
public record PlanComparison(Mode mode, String reason, List<Field> fields,
                             List<Evidence> original,List<Evidence> candidate) {
    public enum Mode { FIELD_COMPARISON, SIDE_BY_SIDE }
    public record Field(String metric,Optional<Evidence> original,Optional<Evidence> candidate) {}
    public PlanComparison {
        fields=List.copyOf(fields);
        original=List.copyOf(original);
        candidate=List.copyOf(candidate);
    }
}
