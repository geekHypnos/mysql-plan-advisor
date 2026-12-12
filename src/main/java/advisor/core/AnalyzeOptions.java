package advisor.core;

/** Heuristic screening thresholds, inclusive at both boundaries. */
public record AnalyzeOptions(long minScanRows, double maxFilteredPercent, long minOffset,int maxIndexColumnBytes,int maxIndexBytes,
                             int maxIndexColumns,boolean fixedSortPolicy) {
    public AnalyzeOptions(long rows,double filtered,long offset,int columnBytes,int indexBytes,int columns){
        this(rows,filtered,offset,columnBytes,indexBytes,columns,false);
    }
    public AnalyzeOptions withFixedSortPolicy(){
        return withFixedSortPolicy(maxIndexColumns);
    }
    public AnalyzeOptions withFixedSortPolicy(int columns){
        return new AnalyzeOptions(minScanRows,maxFilteredPercent,minOffset,maxIndexColumnBytes,maxIndexBytes,columns,true);
    }
    public static final AnalyzeOptions DEFAULT = new AnalyzeOptions(1000, 10.0);

    public AnalyzeOptions(long rows,double filtered){this(rows,filtered,10_000);}
    public AnalyzeOptions(long rows,double filtered,long offset){this(rows,filtered,offset,767,3072);}
    public AnalyzeOptions(long rows,double filtered,long offset,int columnBytes,int indexBytes){
        this(rows,filtered,offset,columnBytes,indexBytes,3);
    }
    public AnalyzeOptions {
        if(maxIndexColumns<0 || maxIndexColumns>16)throw new IllegalArgumentException("maxIndexColumns must be in [0,16]");
        if(maxIndexColumnBytes<1 || maxIndexBytes<1)throw new IllegalArgumentException("index byte budgets must be positive");
        if(minOffset<1)throw new IllegalArgumentException("minOffset must be positive");
        if (minScanRows < 1) throw new IllegalArgumentException("minScanRows must be positive");
        if (!Double.isFinite(maxFilteredPercent) || maxFilteredPercent < 0 || maxFilteredPercent > 100)
            throw new IllegalArgumentException("maxFilteredPercent must be in [0,100]");
    }
}
