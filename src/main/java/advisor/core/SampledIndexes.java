package advisor.core;

import java.util.List;

/** Counts describe the visible fixture table, not the application's production distribution. */
public record SampledIndexes(List<IndexCandidate> indexCandidates,List<Count> samples,List<UniqueColumn> uniqueColumns,List<String> warnings){
    public SampledIndexes{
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
