package advisor.core;

/** Inclusive screening thresholds, not a resource limit or a cost model. */
public record VerifyOptions(double divergenceFactor,double hotInclusiveMs,long hotLoops,long timeoutMillis) {
    public static final VerifyOptions DEFAULT=new VerifyOptions(10,100,1000);
    public VerifyOptions(double divergenceFactor,double hotInclusiveMs,long hotLoops){
        this(divergenceFactor,hotInclusiveMs,hotLoops,3000);
    }
    public VerifyOptions {
        if(timeoutMillis<1 || timeoutMillis>4_294_967_295L)throw new IllegalArgumentException("Invalid MySQL timeout");
        if(!Double.isFinite(divergenceFactor)||divergenceFactor<=1 ||
           !Double.isFinite(hotInclusiveMs)||hotInclusiveMs<=0 ||hotLoops<1)
            throw new IllegalArgumentException("Invalid runtime thresholds");
    }
}
