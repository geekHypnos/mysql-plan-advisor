package advisor.core;

import java.util.*;

/** MySQL TRADITIONAL rows in original order. Raw cells preserve absent vs printed NULL. */
public record TraditionalPlan(List<Map<String,String>> rows,List<Finding> findings,List<Explanation> explanations,
                              @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Session session){
    public TraditionalPlan(List<Map<String,String>> rows,List<Finding> findings){this(rows,findings,TraditionalGlossary.describe(rows,Options.DEFAULT),null);}
    public record Explanation(String field,String term,String meaning,boolean highlighted,List<String> paths){
        public Explanation{paths=List.copyOf(paths);}
    }
    public record Capture(boolean warnings,boolean lastQueryCost,double maxQueryCost){
        public static final Capture NONE=new Capture(false,false,9999);
        public Capture{
            if(!Double.isFinite(maxQueryCost) || maxQueryCost<0)throw new IllegalArgumentException("Invalid query cost threshold");
        }
    }
    public record Warning(String level,int code,String message){}
    /** Null = not requested or unavailable (see unavailable); [] = fetched, no retained warnings. */
    public record Session(List<Warning> warnings,Double lastQueryCost,List<String> unavailable){
        public Session{
            if(warnings!=null)warnings=List.copyOf(warnings);
            unavailable=List.copyOf(unavailable);
        }
    }
    public TraditionalPlan {rows=rows.stream().map(Map::copyOf).toList();findings=List.copyOf(findings);explanations=List.copyOf(explanations);}
    public record Options(Set<String> selectTypes,Set<String> accessTypes,long maxRows,double maxFiltered,Set<String> extraHighlights){
        public Options(Set<String> selectTypes,Set<String> accessTypes,long maxRows,double maxFiltered){
            this(selectTypes,accessTypes,maxRows,maxFiltered,Set.of("Using filesort","Using temporary"));
        }
        public static final Options DEFAULT=new Options(Set.of(),Set.of("ALL"),10000,100);
        public Options{
            selectTypes=Set.copyOf(selectTypes);accessTypes=Set.copyOf(accessTypes);extraHighlights=Set.copyOf(extraHighlights);
            if(maxRows<0 || !Double.isFinite(maxFiltered) || maxFiltered<0 || maxFiltered>100)
                throw new IllegalArgumentException("Invalid TRADITIONAL thresholds");
        }
    }
}
