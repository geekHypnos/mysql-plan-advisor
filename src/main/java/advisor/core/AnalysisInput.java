package advisor.core;

public record AnalysisInput(String sql, ExplainPlan plan, AnalyzeOptions options) {}
