package advisor.core;

import java.util.*;
import java.sql.*;

/** SELECT rewrites in SOAR registration order. Optional metadata reads, no user query execution. */
public record SelectRewriteSequence(List<Step> steps) {
    public SelectRewriteSequence { steps=List.copyOf(steps); }

    public enum Rule {
        STAR_TO_COLUMNS, HAVING, ORDER_BY_NULL_ACCEPT_UNORDERED, UNION_ALL_ACCEPT_DUPLICATES,
        OR_TO_IN, SUB_TO_JOIN, DISTINCT_STAR, ALWAYS_TRUE, COUNT_STAR, RM_PARENTHESIS
    }
    /** Evidence and preconditions belong to this candidate relative to inputSql, not to step zero. */
    public record Step(Rule rule,String inputSql,Optional<OfflineSqlCandidate> candidate,String reason) {}

    /** Empty if none of the requested rules produced a candidate. */
    public Optional<String> candidateSql(){
        return steps.reversed().stream().flatMap(step->step.candidate().stream())
                .map(OfflineSqlCandidate::candidateSql).findFirst();
    }

    static SelectRewriteSequence apply(Connection borrowed,String sql,Set<Rule> requested){
        var selected=EnumSet.noneOf(StatementRewriteSequence.Rule.class);
        for(var r:requested)selected.add(StatementRewriteSequence.Rule.valueOf(r.name()));
        var result=StatementRewriteSequence.apply(borrowed,sql,selected,true);
        return new SelectRewriteSequence(result.steps().stream()
                .map(s->new Step(Rule.valueOf(s.rule().name()),s.inputSql(),s.candidate(),s.reason())).toList());
    }
}
