package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.upsert.*;

/** A single statement, processed once per enabled SOAR registration. Never executes input or candidates. */
public record StatementRewriteSequence(List<Step> steps) {
    public StatementRewriteSequence {steps=List.copyOf(steps);}
    private enum Form { SELECT, INSERT, REPLACE, UPDATE, DELETE, CREATE, TRUNCATE, OTHER }
    // mergealter has a separate batch dispatcher. The other 17 tuning registrations operate on single statements.
    public enum Rule {
        DML_TO_SELECT(Form.UPDATE,Form.DELETE,Form.INSERT,Form.REPLACE),
        STAR_TO_COLUMNS(Form.SELECT,Form.INSERT,Form.REPLACE), INSERT_COLUMNS(Form.INSERT,Form.REPLACE), HAVING(Form.SELECT),
        ORDER_BY_NULL_ACCEPT_UNORDERED(Form.SELECT), UNION_ALL_ACCEPT_DUPLICATES(Form.SELECT), OR_TO_IN(Form.SELECT), IN_NULL(Form.values()), OR_TO_UNION(Form.values()),
        DML_ORDER_ACCEPT_ORDER_INDEPENDENT(Form.UPDATE,Form.DELETE), SUB_TO_JOIN(Form.SELECT), JOIN_TO_SUB(Form.values()), DISTINCT_STAR(Form.SELECT), STANDARD(Form.values()),
        ALWAYS_TRUE(Form.SELECT,Form.UPDATE,Form.DELETE), COUNT_STAR(Form.SELECT), ENGINE_ACCEPT_INNODB(Form.CREATE), AUTO_INCREMENT_ACCEPT_RESET(Form.CREATE),
        INTEGER_WIDTH_ACCEPT_LEGACY(Form.CREATE), TRUNCATE_ACCEPT_DDL(Form.DELETE), RM_PARENTHESIS(Form.SELECT,Form.UPDATE,Form.DELETE), DELIMITER(Form.values());
        private final Set<Form> inputs;
        Rule(Form... inputs){this.inputs=Set.of(inputs);}
    }

    /** Evidence spans are relative to inputSql, not to the first statement in the sequence. */
    public record Step(Rule rule,String inputSql,Optional<OfflineSqlCandidate> candidate,String reason,String structuralReasonCode){
        public Step(Rule rule,String inputSql,Optional<OfflineSqlCandidate> candidate,String reason){this(rule,inputSql,candidate,reason,null);}
    }
    public record Outcome(String sql,String status,List<String> preconditions){
        public Outcome{preconditions=List.copyOf(preconditions);}
    }
    public Optional<Outcome> outcome(){
        var notes=new LinkedHashSet<String>(); OfflineSqlCandidate last=null;
        for(var step:steps)if(step.candidate().isPresent()){
            last=step.candidate().get();notes.addAll(last.preconditions());
        }
        return last==null?Optional.empty():Optional.of(new Outcome(last.candidateSql(),last.status(),List.copyOf(notes)));
    }
    private static Form form(Statement stmt,boolean surfaceOnly){
        return switch(stmt){
            case Select s -> Form.SELECT;
            case Insert i -> Form.INSERT;
            case Upsert u when u.getUpsertType()==UpsertType.REPLACE -> Form.REPLACE;
            case Delete d -> Form.DELETE;
            case Update u -> Form.UPDATE;
            case CreateTable t -> Form.CREATE;
            default -> {if(surfaceOnly)yield Form.OTHER;throw new IllegalArgumentException("仅支持单条 SELECT、INSERT/REPLACE、UPDATE/DELETE 或 CREATE TABLE。");}
        };
    }
    static StatementRewriteSequence apply(Connection borrowed,String sql,Set<Rule> requested,boolean selectOnly){
        return apply(borrowed,sql,requested,selectOnly,";");
    }
    public static void validateClientDelimiter(String delimiter){
        if(delimiter==null||!delimiter.matches("[;$|/]{1,8}")||delimiter.contains("/*"))
            throw new IllegalArgumentException("仅允许明确的客户端标点分隔符。");
    }
    static StatementRewriteSequence apply(Connection borrowed,String sql,Set<Rule> requested,boolean selectOnly,String delimiter){
        validateClientDelimiter(delimiter);
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))throw new IllegalArgumentException("不支持可执行注释或 hint。");
        // Check client syntax before SQL parsing or any other rule. Otherwise
        // standard could reformat an already terminated client script as SQL.
        if(borrowed==null && requested.contains(Rule.DELIMITER) && SurfaceRewrite.clientBoundary(sql,delimiter))
            return new StatementRewriteSequence(Arrays.stream(Rule.values()).filter(requested::contains)
                    .map(r->new Step(r,sql,Optional.empty(),SurfaceRewrite.CONFLICT)).toList());
        var current=form(OfflineInput.single(!selectOnly && requested.contains(Rule.DML_TO_SELECT)?
                JoinedWritePreview.normalizeUsingDelete(sql):sql),!requested.isEmpty() && Set.of(Rule.STANDARD,Rule.DELIMITER).containsAll(requested));
        if(selectOnly && current!=Form.SELECT)throw new IllegalArgumentException("组合改写仅支持单条 SELECT。");
        var enabled=Set.copyOf(requested);
        if(borrowed!=null){
            var parser=CCJSqlParserUtil.newParser(sql);
            for(var t=parser.getNextToken();t.kind!=0;t=parser.getNextToken())
                if("?".equals(t.image))throw new UnboundParameterException();
        }
        return applyRules(new StarExpansion.Metadata(borrowed),sql,current,enabled,delimiter);
    }
    /** Only an already preflighted local star expansion can authorize the remaining projection steps. */
    static MysqlAdvisor.PreparedLocalSteps localProjection(String sql,Set<Rule> requested){
        var enabled=EnumSet.copyOf(requested);
        if(!enabled.remove(Rule.STAR_TO_COLUMNS) || enabled.isEmpty() ||
                !Set.of(Rule.DISTINCT_STAR,Rule.COUNT_STAR).containsAll(enabled))
            throw new IllegalArgumentException("仅支持星号展开后的去重或计数改写。");
        if(!(OfflineInput.single(sql) instanceof Select source))throw SelectGuard.unsupported();
        // The original may already be the quoted, fully expanded SELECT. Never
        // authorize a dictionary read merely because a wildcard is absent.
        if(enabled.equals(Set.of(Rule.DISTINCT_STAR)) && source instanceof PlainSelect p
                && p.getFromItem() instanceof Table t && p.getSelectItems().stream()
                    .noneMatch(item->item.getExpression() instanceof AllColumns)){
            StarExpansion.requireLocal(t);
            return afterMissingStar(sql,Rule.DISTINCT_STAR,DistinctStar.prepare(sql,p));
        }
        var first=StarExpansion.prepareProjection(sql,source,true,true);
        if(first.isEmpty()){
            if(!enabled.equals(Set.of(Rule.COUNT_STAR)))throw SelectGuard.unsupported();
            return afterMissingStar(sql,Rule.COUNT_STAR,CountStar.prepare(sql,true));
        }
        return c->{
            var metadata=new StarExpansion.Metadata(c);
            var expanded=first.orElseThrow().apply(metadata);
            var steps=new ArrayList<Step>();
            steps.add(new Step(Rule.STAR_TO_COLUMNS,sql,Optional.of(expanded),""));
            steps.addAll(applyRules(metadata,expanded.candidateSql(),Form.SELECT,enabled,";").steps());
            return List.copyOf(steps);
        };
    }
    private static MysqlAdvisor.PreparedLocalSteps afterMissingStar(String sql,Rule next,StarExpansion.Prepared prepared){
        var skip=new Step(Rule.STAR_TO_COLUMNS,sql,Optional.empty(),"当前投影没有需要展开的星号。");
        return c->{
            try{return List.of(skip,new Step(next,sql,Optional.of(prepared.build(c)),""));}
            catch(SQLException e){return List.of(skip,new Step(next,sql,Optional.empty(),"未能读取该规则所需的表元数据。"));}
            catch(IllegalArgumentException e){return List.of(skip,new Step(next,sql,Optional.empty(),Objects.toString(e.getMessage(),"规则前提未满足。")));}
        };
    }
    private static StatementRewriteSequence applyRules(StarExpansion.Metadata metadata,String sql,Form current,Set<Rule> enabled,String delimiter){
        boolean preview=false;
        var steps=new ArrayList<Step>();
        for(var rule:Rule.values()){
            if(!enabled.contains(rule))continue;
            if(!rule.inputs.contains(current)){
                steps.add(new Step(rule,sql,Optional.empty(),"规则不适用于当前语句类型："+current+"。"));continue;
            }
            OfflineSqlCandidate c;
            try{c=run(rule,current,metadata,sql,delimiter,enabled.contains(Rule.DELIMITER));}
            catch(SQLException unavailable){
                steps.add(new Step(rule,sql,Optional.empty(),"未能读取该规则所需的表元数据。"));continue;
            }catch(InvalidCountGrouping invalid){
                steps.add(new Step(rule,sql,Optional.empty(),invalid.getMessage(),invalid.code()));continue;
            }catch(IllegalArgumentException refused){
                steps.add(new Step(rule,sql,Optional.empty(),Objects.toString(refused.getMessage(),"规则前提未满足。")));continue;
            }
            if(rule==Rule.DML_TO_SELECT){current=Form.SELECT;preview=true;}
            if(rule==Rule.TRUNCATE_ACCEPT_DDL)current=Form.TRUNCATE;
            // A rewrite of a SELECT preview is still not a replacement for the original write.
            if(preview && !"ACCESS_PREVIEW_ONLY".equals(c.status()))
                c=new OfflineSqlCandidate(c.ruleCode(),c.candidateSql(),"ACCESS_PREVIEW_ONLY",c.evidence(),c.preconditions());
            steps.add(new Step(rule,sql,Optional.of(c),""));sql=c.candidateSql();
        }
        return new StatementRewriteSequence(steps);
    }
    private static Connection metadata(Connection c){
        if(c==null)throw new IllegalArgumentException("该规则需要当前会话的表元数据；离线不推断。");
        return c;
    }
    private static OfflineSqlCandidate run(Rule rule,Form current,StarExpansion.Metadata cache,String sql,String delimiter,boolean finish)throws SQLException{
        var c=cache.borrowed;
        return switch(rule){
            case IN_NULL, OR_TO_UNION, JOIN_TO_SUB -> throw new IllegalArgumentException("固定版上游注册函数不修改 SQL。");
            case STANDARD -> SurfaceRewrite.standard(sql,!finish || delimiter.equals(";"));
            case DELIMITER -> SurfaceRewrite.delimiter(sql,delimiter);
            case DML_TO_SELECT -> DmlPreview.create(sql);
            case STAR_TO_COLUMNS -> current==Form.SELECT?StarExpansion.expandWith(cache,sql):InsertColumns.expandSourceStars(metadata(c),sql);
            case INSERT_COLUMNS -> InsertColumns.expand(metadata(c),sql);
            case HAVING -> HavingRewrite.push(c,sql);
            case ORDER_BY_NULL_ACCEPT_UNORDERED -> UnorderedGroups.rewrite(sql,true);
            case UNION_ALL_ACCEPT_DUPLICATES -> UnionAllRewriter.rewrite(sql,true);
            case OR_TO_IN -> OrToIn.rewrite(c,sql);
            case DML_ORDER_ACCEPT_ORDER_INDEPENDENT -> DmlOrderRewrite.remove(sql,true);
            case SUB_TO_JOIN -> MembershipJoin.rewrite(c,sql);
            case DISTINCT_STAR -> DistinctStar.removeWith(cache,sql);
            case ALWAYS_TRUE -> current==Form.SELECT?ConstantFilter.remove(sql):WriteWhereRewrite.apply(sql,true);
            case COUNT_STAR -> CountStar.expandWith(cache,sql);
            case ENGINE_ACCEPT_INNODB -> CreateOptionsRewrite.rewrite(sql,CreateOptionsRewrite.Option.ENGINE,true);
            case AUTO_INCREMENT_ACCEPT_RESET -> CreateOptionsRewrite.rewrite(sql,CreateOptionsRewrite.Option.AUTO_INCREMENT,true);
            case INTEGER_WIDTH_ACCEPT_LEGACY -> IntegerWidths.normalize(sql,true);
            case TRUNCATE_ACCEPT_DDL -> TruncateRewrite.preview(sql,true);
            case RM_PARENTHESIS -> current==Form.SELECT?PredicateParentheses.remove(sql):WriteWhereRewrite.apply(sql,false);
        };
    }
}
