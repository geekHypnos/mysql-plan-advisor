package advisor.core;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.*;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Table;

/** Pending validation only. All edits use coordinates from the same source tree. */
public record OptimizationCandidates(List<Choice> choices,List<Skip> skips) {
    public record Edit(String rule,int blockId,Evidence.Span span) {}
    public record Choice(String id,@JsonIgnore String sql,List<Edit> edits,List<String> preconditions) {
        public Choice { edits=List.copyOf(edits);preconditions=List.copyOf(preconditions); }
        @Override public String toString(){return id+":"+edits;}
    }
    public record Skip(String rule,Evidence.Span span,String reasonCode,String reason) {}
    public OptimizationCandidates { choices=List.copyOf(choices);skips=List.copyOf(skips); }

    static OptimizationCandidates generate(ParsedQuery q,AnalysisReport report,SqlRules.Matches matches,
                                           MetadataReader metadata,boolean validDates) {
        var choices=new ArrayList<Choice>();
        var skips=new ArrayList<Skip>();
        if(!(q.ast().getFromItem() instanceof Table) || !SelectGuard.list(q.ast().getJoins()).isEmpty()
                || q.ast().getGroupBy()!=null || q.ast().getOrderByElements()!=null || q.ast().getLimit()!=null)
            return new OptimizationCandidates(List.of(),List.of(new Skip("AUTO",null,"UNSUPPORTED_AUTO_SHAPE","仅支持单表无分组、排序和截断的列投影。")));
        var singles=new ArrayList<RewriteCandidate>();
        for(var m:matches.ranges()){
            if(m.period()!=SqlRules.Period.DAY || !conjunct(q.ast().getWhere(),m.predicate())){
                skips.add(new Skip(m.code(),m.span(),"UNSUPPORTED_PREDICATE","只自动替换独立 AND 分支上的 DATE 等值条件。"));
            }else if(metadata.boundColumn(m.column())==null){
                skips.add(new Skip(m.code(),m.span(),"METADATA_REQUIRED","缺少唯一绑定的列类型，请核对表定义。"));
            }else if(!validDates){
                skips.add(new Skip(m.code(),m.span(),"DATE_INTEGRITY_UNKNOWN","需确认非空日期均完整合法，不能从 sql_mode 推断。"));
            }else eligible(report,m.code(),m.span(),singles,skips);
        }
        for(var m:matches.orToIn()){
            var span=m.predicate().span();
            if(m.terms().stream().anyMatch(t->metadata.boundColumn(t.ref())==null))
                skips.add(new Skip("OR_EQ_TO_IN",span,"METADATA_REQUIRED","请先确认每个 OR 分支的列归属和类型。"));
            else if(!sameInteger(m,metadata))
                skips.add(new Skip("OR_EQ_TO_IN",span,"COMPARISON_DOMAIN_UNPROVEN","仅合并同一整数列及其可表示范围内的非空整数。"));
            else eligible(report,"OR_EQ_TO_IN",span,singles,skips);
        }
        for(var c:singles)add(q.sql(),List.of(c),choices,skips);
        if(singles.size()==2 && singles.getFirst().ruleCode().equals("DATE_EQ_TO_RANGE")
                && singles.getLast().ruleCode().equals("OR_EQ_TO_IN"))
            add(q.sql(),singles,choices,skips);
        if(choices.isEmpty() && skips.isEmpty())
            skips.add(new Skip("AUTO",null,"NO_MATCH","没有适用的日期或同列 OR 改写，请查看原始诊断。"));
        return new OptimizationCandidates(choices,skips);
    }

    private static boolean conjunct(Expression node,Expression wanted){
        if(node==wanted)return true;
        if(node instanceof ParenthesedExpressionList<?> p && p.size()==1)return conjunct(p.getFirst(),wanted);
        return node instanceof AndExpression a && (conjunct(a.getLeftExpression(),wanted)||conjunct(a.getRightExpression(),wanted));
    }
    private static boolean sameInteger(OrToIn match,MetadataReader md){
        var col=md.boundColumn(match.terms().getFirst().ref());
        long max=switch(col.type()){
            case "tinyint" -> 127; case "smallint" -> 32767; case "mediumint" -> 8388607;
            case "int" -> Integer.MAX_VALUE; case "bigint" -> Long.MAX_VALUE; default -> -1;
        };
        // Metadata may not include signedness. Use the intersection of signed and unsigned domains.
        for(var t:match.terms()){
            if(t.family()!=OrToIn.Family.INTEGER || !col.equals(md.boundColumn(t.ref())))return false;
            for(String v:t.values()){
                if(!v.matches("[0-9]{1,19}"))return false;
                try{if(Long.parseLong(v)>max)return false;}catch(NumberFormatException overflow){return false;}
            }
        }
        return true;
    }
    private static void eligible(AnalysisReport report,String rule,Evidence.Span span,
                                 List<RewriteCandidate> singles,List<Skip> skips){
        for(var c:report.rewriteCandidates()){
            if(c.ruleCode().equals(rule) && c.sourceSpan().equals(span) && c.status().equals("PENDING_VALIDATION")){
                singles.add(c);return;
            }
        }
        String reason=report.warnings().stream().filter(w->w.startsWith(rule)).findFirst()
                .orElse("未满足原规则的类型、日期或唯一匹配条件。");
        skips.add(new Skip(rule,span,"RULE_PRECONDITION_NOT_MET",reason));
    }

    static void add(String source,List<RewriteCandidate> steps,List<Choice> out,List<Skip> skips){
        var text=new StringBuilder(source);
        var first=steps.getFirst();
        int boundary=source.length();
        for(var c:steps.stream().sorted(Comparator.comparingInt((RewriteCandidate x)->x.sourceSpan().start()).reversed()).toList()){
            var p=c.sourceSpan();
            String full=c.candidateSql();
            int end=full.length()-(source.length()-p.end());
            if(c.blockId()!=first.blockId() || !c.status().equals("PENDING_VALIDATION") || p.end()>boundary ||
                    end<p.start() || !full.startsWith(source.substring(0,p.start())) || !full.endsWith(source.substring(p.end()))){
                skips.add(new Skip(c.ruleCode(),p,"EDIT_CONFLICT","改写不是同块独立替换或仅供预览，不能组合。"));return;
            }
            text.replace(p.start(),p.end(),full.substring(p.start(),end));
            boundary=p.start();
        }
        String sql=text.toString();
        var required=steps.stream().flatMap(c->c.preconditions().stream()).distinct().toList();
        var edits=steps.stream().map(c->new Edit(c.ruleCode(),c.blockId(),c.sourceSpan())).toList();
        String code=String.join("+",steps.stream().map(RewriteCandidate::ruleCode).toList());
        if(sql.equals(source))skips.add(new Skip(code,first.sourceSpan(),"UNCHANGED_SQL","未改变原文。"));
        else if(out.stream().anyMatch(c->c.sql().equals(sql)&&c.preconditions().equals(required)))
            skips.add(new Skip(code,first.sourceSpan(),"DUPLICATE_CANDIDATE","与已有候选及前提相同。"));
        else if(out.size()>=3)skips.add(new Skip(code,first.sourceSpan(),"CANDIDATE_LIMIT","每条模板最多比较三个候选。"));
        else {
            SelectGuard.parseForAnalysis(sql);
            out.add(new Choice("C"+(out.size()+1),sql,edits,required));
        }
    }
}
