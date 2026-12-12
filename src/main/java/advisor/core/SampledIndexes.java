package advisor.core;

import java.util.List;

/** Counts describe the visible fixture table, not the application's production distribution. */
public record SampledIndexes(List<IndexCandidate> indexCandidates,List<Count> samples,List<UniqueColumn> uniqueColumns,List<String> warnings,Integer aggregateRequests,List<UniqueColumn> fixedNullableAssumptions,int rowGuardRequests,List<GuardedColumn> fixedRowAssumptions){
    public enum RowGuard { NONE, SKIP_OVERSIZED, SOAR_HALF }
    /** Only an observed row beyond the configured limit permits the opt-in 50% ranking fallback. */
    public record GuardedColumn(String table,String column){}
    public SampledIndexes(List<IndexCandidate> candidates,List<Count> counts,List<UniqueColumn> unique,List<String> warnings,Integer requests,List<UniqueColumn> assumptions){
        this(candidates,counts,unique,warnings,requests,assumptions,0,List.of());
    }
    public SampledIndexes(List<IndexCandidate> candidates,List<Count> counts,List<UniqueColumn> unique,List<String> warnings){
        this(candidates,counts,unique,warnings,null,List.of()); // constructed externally; actual submissions not observed
    }
    public SampledIndexes{
        if(rowGuardRequests<0 || aggregateRequests!=null && aggregateRequests<0)throw new IllegalArgumentException("negative probe count");
        fixedRowAssumptions=List.copyOf(fixedRowAssumptions);
        fixedNullableAssumptions=List.copyOf(fixedNullableAssumptions);
        indexCandidates=List.copyOf(indexCandidates);samples=List.copyOf(samples);uniqueColumns=List.copyOf(uniqueColumns);warnings=List.copyOf(warnings);
    }
    /** Every nonempty snapshot has a distinct non-null value per row; this is not an observation of row count. */
    public record UniqueColumn(String table,String column){}
    public record Count(String table,String column,int distinctNonNull,int rows){
        public Count{
            if(rows<=0 || distinctNonNull<0 || distinctNonNull>rows)throw new IllegalArgumentException("invalid column count");
        }
        public double percent(){return 100.0*distinctNonNull/rows;}
    }
}
