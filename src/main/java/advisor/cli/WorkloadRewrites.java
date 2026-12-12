package advisor.cli;

import advisor.core.*;
import advisor.core.StatementRewriteSequence.Rule;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import static advisor.core.StatementRewriteSequence.Rule.*;

/** Only operates on the ranked example, never substitutes the fingerprint or opens a connection. */
final class WorkloadRewrites {
    private static final Map<Rule,String> NAMES=Map.ofEntries(
        Map.entry(IN_NULL,"innull"),Map.entry(OR_TO_UNION,"or2union"),Map.entry(JOIN_TO_SUB,"join2sub"),
        Map.entry(STANDARD,"standard"),Map.entry(DELIMITER,"delimiter"),Map.entry(DML_TO_SELECT,"dml2select"),Map.entry(STAR_TO_COLUMNS,"star2columns"),Map.entry(INSERT_COLUMNS,"insertcolumns"),
        Map.entry(HAVING,"having"),Map.entry(ORDER_BY_NULL_ACCEPT_UNORDERED,"orderbynull"),Map.entry(UNION_ALL_ACCEPT_DUPLICATES,"unionall"),
        Map.entry(OR_TO_IN,"or2in"),Map.entry(DML_ORDER_ACCEPT_ORDER_INDEPENDENT,"dmlorderby"),Map.entry(SUB_TO_JOIN,"sub2join"),
        Map.entry(DISTINCT_STAR,"distinctstar"),Map.entry(ALWAYS_TRUE,"alwaystrue"),Map.entry(COUNT_STAR,"countstar"),
        Map.entry(ENGINE_ACCEPT_INNODB,"innodb"),Map.entry(AUTO_INCREMENT_ACCEPT_RESET,"autoincrement"),
        Map.entry(INTEGER_WIDTH_ACCEPT_LEGACY,"intwidth"),Map.entry(TRUNCATE_ACCEPT_DDL,"truncate"),Map.entry(RM_PARENTHESIS,"rmparenthesis"));
    private static final Set<Rule> RISK=Set.of(ORDER_BY_NULL_ACCEPT_UNORDERED,UNION_ALL_ACCEPT_DUPLICATES,DML_ORDER_ACCEPT_ORDER_INDEPENDENT,
            ENGINE_ACCEPT_INNODB,AUTO_INCREMENT_ACCEPT_RESET,INTEGER_WIDTH_ACCEPT_LEGACY,TRUNCATE_ACCEPT_DDL);
    // Public templates: never interpolate the query, table names, literals or driver errors.
    private static final Map<Rule,String> MISSING_PROOF=Map.of(
            STAR_TO_COLUMNS,"展开星号需要确认当前表的可见列及其顺序。",
            INSERT_COLUMNS,"补写目标列清单需要确认持久表的可见列顺序。",
            HAVING,"前移分组过滤条件需要确认分组列归属和比较类型。",
            OR_TO_IN,"合并 OR 条件需要确认重复引用属于同一列，且列与常量的比较类型相容。",
            COUNT_STAR,"替换 COUNT(列) 需要确认列非空、不会被外连接补空，并保留投影列名。",
            DISTINCT_STAR,"去除 DISTINCT 需要确认投影包含足以排除重复行的非空唯一键。",
            SUB_TO_JOIN,"改写成员子查询需要确认连接键的类型，以及连接不会引入重复行。");
    private static final Set<Rule> OFFLINE_COMPAT=Set.of(ALWAYS_TRUE,DISTINCT_STAR,HAVING,OR_TO_IN,COUNT_STAR,SUB_TO_JOIN);
    private final Set<Rule> selected,consent;
    private final String delimiter;
    WorkloadRewrites(List<String> names,List<String> accepted){this(names,accepted,";");}
    WorkloadRewrites(List<String> names,List<String> accepted,String delimiter){
        StatementRewriteSequence.validateClientDelimiter(delimiter);this.delimiter=delimiter;
        selected=rules(names);consent=rules(accepted);
        if(!selected.containsAll(consent)||!consent.stream().allMatch(r->RISK.contains(r)||OFFLINE_COMPAT.contains(r) && selected.size()==1))throw new IllegalArgumentException("语义确认必须对应已选择且要求确认的改写。");
    }
    private static Set<Rule> rules(List<String> names){
        var result=EnumSet.noneOf(Rule.class);
        for(var name:names)result.add(NAMES.entrySet().stream().filter(e->e.getValue().equals(name)).findFirst()
                .orElseThrow(()->new IllegalArgumentException("未知或尚未接入的 SOAR 单语句改写名。")).getKey());
        return result;
    }
    MysqlAdvisor.PreparedLocalSteps prepareLocalMetadata(String sql,boolean write){
        try{
            var sdk=new MysqlAdvisor();
            if(write && selected.contains(STAR_TO_COLUMNS))
                return sdk.prepareLocalWriteProjection(sql,selected.contains(INSERT_COLUMNS));
            if(!write && selected.size()>1 && selected.contains(STAR_TO_COLUMNS))
                return sdk.prepareLocalSelectProjection(sql,selected);
            if(selected.size()!=1)return null;
            var rule=selected.iterator().next();
            var single=sdk.prepareLocalRewriteMetadata(sql,rule).orElse(null);
            return single==null?null:c->List.of(new StatementRewriteSequence.Step(rule,sql,Optional.of(single.build(c)),""));
        }
        catch(InvalidCountGrouping invalid){throw invalid;}
        catch(IllegalArgumentException|net.sf.jsqlparser.parser.TokenMgrException unsupported){return null;}
    }
    boolean countOnly(){return selected.size()==1 && selected.contains(COUNT_STAR);}
    boolean writeProjectionOnly(){return !selected.isEmpty() && Set.of(INSERT_COLUMNS,STAR_TO_COLUMNS).containsAll(selected);}
    boolean offlineOnlyPreview(){return !Collections.disjoint(consent,OFFLINE_COMPAT);}
    record Preview(String sql,String kind,int candidateIndex){}
    Preview preview(ObjectNode item,String sql,boolean include,java.sql.Connection borrowed){
        return preview(item,sql,include,borrowed,null);
    }
    Preview preview(ObjectNode item,String sql,boolean include,java.sql.Connection borrowed,MysqlAdvisor.PreparedLocalSteps local){
        if(sql==null || sql.codePointCount(0,sql.length())>=10000)return null; // retain NO_SAMPLE/POSSIBLY_TRUNCATED
        var enabled=EnumSet.noneOf(Rule.class);enabled.addAll(selected);enabled.removeAll(RISK);enabled.addAll(consent);
        var steps=item.putArray("rewriteSteps");var done=new EnumMap<Rule,StatementRewriteSequence.Step>(Rule.class);
        if(offlineOnlyPreview()){
            var previewRule=consent.iterator().next();
            try{done.put(previewRule,new StatementRewriteSequence.Step(previewRule,sql,Optional.of(switch(previewRule){
                case ALWAYS_TRUE->FixedAlwaysTrue.preview(sql);
                case DISTINCT_STAR->new MysqlAdvisor().previewUnprovenDistinctStar(sql);
                case COUNT_STAR->new MysqlAdvisor().previewUnprovenCountStar(sql);
                case SUB_TO_JOIN->new MysqlAdvisor().previewUnprovenMembership(sql);
                case OR_TO_IN->new MysqlAdvisor().previewUnprovenOrToIn(sql);
                case HAVING->new MysqlAdvisor().previewUnprovenGroupedHaving(sql);
                default->throw new IllegalStateException();
            }),""));}
            catch(IllegalArgumentException|net.sf.jsqlparser.parser.TokenMgrException refused){
                done.put(previewRule,new StatementRewriteSequence.Step(previewRule,sql,Optional.empty(),switch(previewRule){
                    case SUB_TO_JOIN->refused instanceof UnboundParameterException
                            ?"子查询对照需要完整样本，不能含未绑定参数。"
                            :RewriteExplanation.reviewedOr(refused.getMessage(),"固定版对照只支持不同基础表之间的单列 IN 或 NOT IN。");
                    case COUNT_STAR->"固定版 COUNT 预览需要直接列参数，不推断表达式或带注释的文本。";
                    case OR_TO_IN->refused instanceof advisor.core.UnboundParameterException
                            ?"OR 合并预览需要完整样本，不能含未绑定参数。"
                            :RewriteExplanation.reviewedOr(refused.getMessage(),"OR 合并预览只处理基础表上列来源明确的 WHERE 或 JOIN ON 条件。");
                    case HAVING->"离线 HAVING 预览仅前移单表直接分组键条件，不前移聚合或聚合别名。";
                    case ALWAYS_TRUE->"没有可应用的固定版恒真改写，或输入超出支持的单查询块范围。";
                    case DISTINCT_STAR->RewriteExplanation.reviewedOr(refused.getMessage(),"仅支持单表直接投影 DISTINCT * 或同表限定星号的离线预览。");
                    default->throw new IllegalStateException();
                }));
            }
        }else if(local!=null){
            try{for(var step:local.build(borrowed))done.put(step.rule(),step);}
            catch(IllegalArgumentException|java.sql.SQLException invalid){
                String reason=invalid instanceof java.sql.SQLException?"未能读取该规则所需的表元数据。":
                        Objects.toString(invalid.getMessage(),"规则前提未满足。");
                for(var rule:enabled)done.put(rule,new StatementRewriteSequence.Step(rule,sql,Optional.empty(),reason));
            }
        }else if(!enabled.isEmpty())try{
            var sdk=new MysqlAdvisor();var sequence=borrowed==null?sdk.rewriteStatement(sql,enabled,delimiter):sdk.rewriteStatement(borrowed,sql,enabled);
            for(var step:sequence.steps())done.put(step.rule(),step);
        }catch(IllegalArgumentException|net.sf.jsqlparser.parser.TokenMgrException bad){
            if(item.path("candidates").isEmpty())item.set("rewrite",WorkloadOnline.stage("NOT_ATTEMPTED","UNSUPPORTED_REWRITE_INPUT","所选组合仅处理受支持的完整单语句，不执行输入。"));return null;
        }
        var preconditions=new LinkedHashSet<String>();boolean changedSemantics=false,accessPreview=false,formatOnly=true;
        OfflineSqlCandidate last=null;int inputVersion=0;
        for(var rule:Rule.values())if(selected.contains(rule)){
            var node=steps.addObject().put("rule",NAMES.get(rule)).put("inputVersion",inputVersion)
                    .put("inputSource",inputVersion==0?"example.query":"/rewriteVersions/"+(inputVersion-1))
                    .put("spanConvention","UTF16_HALF_OPEN");
            var step=done.get(rule);
            if(step==null){node.put("reasonCode","SEMANTIC_CONSENT_REQUIRED").put("explanation","此规则可能改变语义；需要单独确认后才生成候选。");continue;}
            if(step.candidate().isEmpty()){
                String why=step.reason();
                node.put("reasonCode",step.structuralReasonCode()!=null?step.structuralReasonCode():why.startsWith("固定版上游注册函数")?"UPSTREAM_NO_OP":why.contains("元数据")?"METADATA_REQUIRED":why.startsWith("规则不适用于")?"STATEMENT_TYPE_NOT_APPLICABLE":"RULE_PRECONDITION_NOT_MET");
                node.put("explanation",RewriteExplanation.publicText(rule,why,node.path("reasonCode").asText()));
                if(borrowed==null && "METADATA_REQUIRED".equals(node.path("reasonCode").asText()) && MISSING_PROOF.containsKey(rule))
                    node.put("explanation",MISSING_PROOF.get(rule));
                if(include)item.withObjectProperty("_private").withArray("rewriteDetails").addObject().put("rule",NAMES.get(rule)).put("reason",why);
                continue;
            }
            formatOnly&=rule==STANDARD||rule==DELIMITER;last=step.candidate().get();preconditions.addAll(last.preconditions());
            accessPreview|=rule==DML_TO_SELECT;changedSemantics|=RISK.contains(rule)||offlineOnlyPreview();
            node.put("reasonCode","CANDIDATE_GENERATED").put("outputVersion",++inputVersion);
            if(rule==SUB_TO_JOIN && offlineOnlyPreview())node.put("explanation",String.join("",last.preconditions()));
            var positions=node.putArray("locations");
            for(var e:last.evidence())if(e.span()!=null)positions.addObject().put("start",e.span().start()).put("end",e.span().end());
            if(include)item.withObjectProperty("_private").withArray("rewriteVersions").add(last.candidateSql());
        }
        if(last==null){if(item.path("candidates").isEmpty())item.set("rewrite",WorkloadOnline.stage("NO_CANDIDATE","NO_APPLICABLE_REWRITE","没有生成候选；各规则原因见 rewriteSteps。"));return null;}
        var candidate=item.withArray("candidates").addObject().put("ruleCode",last.ruleCode()).put("maskedSql",last.ruleCode().equals("delimiter")&&!delimiter.equals(";")?WorkloadOnline.masked(done.get(DELIMITER).inputSql())+" "+delimiter:WorkloadOnline.masked(last.candidateSql()))
                .put("kind",accessPreview?"ACCESS_PREVIEW_ONLY":changedSemantics?"SEMANTICS_CHANGE_PREVIEW":formatOnly?"FORMAT_ONLY":"PENDING_VALIDATION")
                .put("semanticsChangeAccepted",changedSemantics).put("executableDisplay",false);
        if(consent.contains(SUB_TO_JOIN))candidate.put("comparisonOnly",true);
        var conditions=candidate.putArray("preconditions");preconditions.forEach(conditions::add);
        if(include)item.withObjectProperty("_private").withArray("candidateSql").add(last.candidateSql());
        item.set("rewrite",WorkloadOnline.stage("COMPLETED","CANDIDATE_GENERATED","已按规则顺序生成预览；未执行，未验证结果或性能。"));
        return new Preview(last.candidateSql(),candidate.path("kind").asText(),item.withArray("candidates").size()-1);
    }
}
