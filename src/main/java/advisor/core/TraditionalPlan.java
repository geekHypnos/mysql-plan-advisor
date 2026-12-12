package advisor.core;

import java.util.*;
import java.sql.*;

/** MySQL TRADITIONAL rows in original order. Raw cells preserve absent vs printed NULL. */
public record TraditionalPlan(List<Map<String,String>> rows,List<Finding> findings,List<Explanation> explanations,
                              @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Session session){
    public TraditionalPlan(List<Map<String,String>> rows,List<Finding> findings){this(rows,findings,TraditionalGlossary.describe(rows,Options.DEFAULT),null);}
    public record Explanation(String field,String term,String meaning,boolean highlighted,List<String> paths){
        public Explanation{paths=List.copyOf(paths);}
    }
    /** Translate the same observed cells as the fixed SOAR callback; does not collect or execute anything. */
    public TraditionalPlan withFixedGlossary(Options options){
        return new TraditionalPlan(rows,findings,TraditionalGlossary.describe(rows,options,true),session);
    }
    public record Capture(boolean warnings,boolean lastQueryCost,double maxQueryCost){
        public static final Capture NONE=new Capture(false,false,9999);
        /** Optional telemetry may be absent; a lost/cancelled session must not be used for another request. */
        public static void rethrowSessionFailure(SQLException failure)throws SQLException{
            if(Thread.currentThread().isInterrupted())throw failure;
            for(Throwable cause:failure){
                if(!(cause instanceof SQLException sql))continue;
                String state=Objects.toString(sql.getSQLState(),"");
                if(sql instanceof SQLTimeoutException timeout)throw timeout;
                if(sql.getErrorCode()==3024 || state.equals("HYT00") || state.equals("HYT01"))
                    throw new SQLTimeoutException("Session query timed out",state,sql.getErrorCode(),failure);
                if(sql instanceof SQLRecoverableException || sql instanceof SQLNonTransientConnectionException ||
                        sql instanceof SQLTransientConnectionException || state.startsWith("08") ||
                        state.equals("HY008") || state.equals("70100"))throw failure;
            }
        }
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
        private static Set<String> nonemptyTerms(Set<String> terms){
            var normalized=new HashSet<>(terms);normalized.remove("");return Set.copyOf(normalized);
        }
        public Options{
            selectTypes=nonemptyTerms(selectTypes);accessTypes=nonemptyTerms(accessTypes);extraHighlights=Set.copyOf(extraHighlights);
            if(maxRows<0 || !Double.isFinite(maxFiltered) || maxFiltered<0 || maxFiltered>100)
                throw new IllegalArgumentException("Invalid TRADITIONAL thresholds");
        }
    }
}
