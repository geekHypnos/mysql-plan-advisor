package advisor.core;

import java.util.List;

/** Findings remain available when metadata-dependent suggestions are unavailable. */
public record AnalysisReport(List<Finding> findings, List<IndexCandidate> indexCandidates,
                             List<RewriteCandidate> rewriteCandidates, List<String> warnings) {
    public AnalysisReport {
        findings=List.copyOf(findings); warnings=List.copyOf(warnings);
        indexCandidates=List.copyOf(indexCandidates); rewriteCandidates=List.copyOf(rewriteCandidates);
    }
}
