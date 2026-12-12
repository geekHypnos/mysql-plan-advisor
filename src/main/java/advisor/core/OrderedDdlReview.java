package advisor.core;

import java.util.*;

/** Positions belong to the explicitly ordered input list, never to a digest ranking. */
public record OrderedDdlReview(List<RepeatedTarget> repeated,String reasonCode,Optional<AlterMergeCandidate> candidate,List<IndexNameHistory.Step> indexNameHistory,List<RepeatedTarget> fixedRepeated){
    public OrderedDdlReview(List<RepeatedTarget> repeated,String reasonCode,Optional<AlterMergeCandidate> candidate,List<IndexNameHistory.Step> history){this(repeated,reasonCode,candidate,history,repeated);}
    public OrderedDdlReview(List<RepeatedTarget> repeated,String reasonCode,Optional<AlterMergeCandidate> candidate){this(repeated,reasonCode,candidate,List.of());}
    /** Only a source coordinate is safe to expose; parser messages can contain original SQL. */
    public static final class UnsupportedStatement extends IllegalArgumentException {
        private final int index;
        UnsupportedStatement(int index){super("Unsupported ordered DDL at index "+index);this.index=index;}
        public int statementIndex(){return index;}
    }
    public record Location(int statementIndex,Evidence.Span span){}
    public record RepeatedTarget(String target,List<Location> locations){
        public RepeatedTarget{locations=List.copyOf(locations);}
    }
    public OrderedDdlReview{fixedRepeated=List.copyOf(fixedRepeated);indexNameHistory=List.copyOf(indexNameHistory);repeated=List.copyOf(repeated);}
}
