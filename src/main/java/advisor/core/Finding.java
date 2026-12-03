package advisor.core;

import java.util.List;

public record Finding(String code, Severity severity, String message, List<Evidence> evidence, String recommendation) {
    public enum Severity { INFO, WARNING, ERROR }
    public Finding { evidence = List.copyOf(evidence); }
}
