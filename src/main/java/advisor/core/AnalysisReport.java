package advisor.core;

import java.util.List;

/** Findings remain available when metadata-dependent suggestions are unavailable. */
public record AnalysisReport(List<Finding> findings, List<IndexCandidate> indexCandidates,
                             List<RewriteCandidate> rewriteCandidates, List<String> warnings,
                             List<IndexSuffixOmission> indexSuffixOmissions,
                             @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                             FixedIndexView comparisonOnlyIndexReferences) {
    public record DisplayBinding(int queryBlock,String alias,String column,String physicalTable,String displayTable){}
    public record FixedIndexView(boolean supplemental,List<IndexCandidate> keys,List<DisplayBinding> displayBindings){
        public FixedIndexView(boolean supplemental,List<IndexCandidate> keys){this(supplemental,keys,List.of());}
        public FixedIndexView{keys=List.copyOf(keys);displayBindings=List.copyOf(displayBindings);}
    }
    public AnalysisReport(List<Finding> findings,List<IndexCandidate> indexCandidates,List<RewriteCandidate> rewriteCandidates,
                          List<String> warnings,List<IndexSuffixOmission> omissions){
        this(findings,indexCandidates,rewriteCandidates,warnings,omissions,null);
    }
    /** A structural reason, not a missing-metadata warning or a cost estimate. */
    public record IndexSuffixOmission(int queryBlock,String clause,String reasonCode){}
    public AnalysisReport(List<Finding> findings,List<IndexCandidate> indexCandidates,List<RewriteCandidate> rewriteCandidates,List<String> warnings){
        this(findings,indexCandidates,rewriteCandidates,warnings,List.of());
    }
    public AnalysisReport {
        findings=List.copyOf(findings); warnings=List.copyOf(warnings);indexSuffixOmissions=List.copyOf(indexSuffixOmissions);
        indexCandidates=List.copyOf(indexCandidates); rewriteCandidates=List.copyOf(rewriteCandidates);
    }
}
