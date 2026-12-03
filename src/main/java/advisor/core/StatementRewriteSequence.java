package advisor.core;

import java.sql.*;
import java.util.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.upsert.*;

/** A single statement, processed once per enabled SOAR registration. Never executes input or candidates. */
public record StatementRewriteSequence(List<Step> steps) {
    public StatementRewriteSequence {steps=List.copyOf(steps);}
    private enum Form { SELECT, INSERT, REPLACE, UPDATE, DELETE, CREATE, TRUNCATE }
    // mergealter has a separate batch dispatcher. The other 17 tuning registrations operate on single statements.
    public enum Rule {
        DML_TO_SELECT(Form.UPDATE,Form.DELETE,Form.INSERT,Form.REPLACE),
        STAR_TO_COLUMNS(Form.SELECT,Form.INSERT,Form.REPLACE), INSERT_COLUMNS(Form.INSERT,Form.REPLACE), HAVING(Form.SELECT),
        ORDER_BY_NULL_ACCEPT_UNORDERED(Form.SELECT), UNION_ALL_ACCEPT_DUPLICATES(Form.SELECT), OR_TO_IN(Form.SELECT),
        DML_ORDER_ACCEPT_ORDER_INDEPENDENT(Form.UPDATE,Form.DELETE), SUB_TO_JOIN(Form.SELECT), DISTINCT_STAR(Form.SELECT),
        ALWAYS_TRUE(Form.SELECT,Form.UPDATE,Form.DELETE), COUNT_STAR(Form.SELECT), ENGINE_ACCEPT_INNODB(Form.CREATE), AUTO_INCREMENT_ACCEPT_RESET(Form.CREATE),
        INTEGER_WIDTH_ACCEPT_LEGACY(Form.CREATE), TRUNCATE_ACCEPT_DDL(Form.DELETE), RM_PARENTHESIS(Form.SELECT,Form.UPDATE,Form.DELETE);
        private final Set<Form> inputs;
        Rule(Form... inputs){this.inputs=Set.of(inputs);}
    }

    /** Evidence spans are relative to inputSql, not to the first statement in the sequence. */
    public record Step(Rule rule,String inputSql,Optional<OfflineSqlCandidate> candidate,String reason){}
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
    private static Form form(Statement stmt){
        return switch(stmt){
            case Select s -> Form.SELECT;
            case Insert i -> Form.INSERT;
            case Upsert u when u.getUpsertType()==UpsertType.REPLACE -> Form.REPLACE;
            case Delete d -> Form.DELETE;
            case Update u -> Form.UPDATE;
            case CreateTable t -> Form.CREATE;
            default -> throw new IllegalArgumentException("仅支持单条 SELECT、INSERT/REPLACE、UPDATE/DELETE 或 CREATE TABLE。");
        };
    }
    static StatementRewriteSequence apply(Connection borrowed,String sql,Set<Rule> requested,boolean selectOnly){
        if(sql==null || sql.contains("/*!") || sql.contains("/*+"))throw new IllegalArgumentException("不支持可执行注释或 hint。");
        var current=form(OfflineInput.single(!selectOnly && requested.contains(Rule.DML_TO_SELECT)?
                JoinedWritePreview.normalizeUsingDelete(sql):sql));
        if(selectOnly && current!=Form.SELECT)throw new IllegalArgumentException("组合改写仅支持单条 SELECT。");
        var enabled=Set.copyOf(requested);
        if(borrowed!=null){
            var parser=CCJSqlParserUtil.newParser(sql);
            for(var t=parser.getNextToken();t.kind!=0;t=parser.getNextToken())
                if("?".equals(t.image))throw new UnboundParameterException();
        }
        boolean preview=false;
        var steps=new ArrayList<Step>();
        for(var rule:Rule.values()){
            if(!enabled.contains(rule))continue;
            if(!rule.inputs.contains(current)){
                steps.add(new Step(rule,sql,Optional.empty(),"规则不适用于当前语句类型："+current+"。"));continue;
            }
            OfflineSqlCandidate c;
            try{c=run(rule,current,borrowed,sql);}
            catch(SQLException unavailable){
                steps.add(new Step(rule,sql,Optional.empty(),"未能读取该规则所需的表元数据。"));continue;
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
    private static OfflineSqlCandidate run(Rule rule,Form current,Connection c,String sql)throws SQLException{
        return switch(rule){
            case DML_TO_SELECT -> DmlPreview.create(sql);
            case STAR_TO_COLUMNS -> current==Form.SELECT?StarExpansion.expand(metadata(c),sql):InsertColumns.expandSourceStars(metadata(c),sql);
            case INSERT_COLUMNS -> InsertColumns.expand(metadata(c),sql);
            case HAVING -> HavingRewrite.push(c,sql);
            case ORDER_BY_NULL_ACCEPT_UNORDERED -> UnorderedGroups.rewrite(sql,true);
            case UNION_ALL_ACCEPT_DUPLICATES -> UnionAllRewriter.rewrite(sql,true);
            case OR_TO_IN -> OrToIn.rewrite(metadata(c),sql);
            case DML_ORDER_ACCEPT_ORDER_INDEPENDENT -> DmlOrderRewrite.remove(sql,true);
            case SUB_TO_JOIN -> MembershipJoin.rewrite(metadata(c),sql);
            case DISTINCT_STAR -> DistinctStar.remove(metadata(c),sql);
            case ALWAYS_TRUE -> current==Form.SELECT?ConstantFilter.remove(sql):WriteWhereRewrite.apply(sql,true);
            case COUNT_STAR -> CountStar.expand(metadata(c),sql);
            case ENGINE_ACCEPT_INNODB -> CreateOptionsRewrite.rewrite(sql,CreateOptionsRewrite.Option.ENGINE,true);
            case AUTO_INCREMENT_ACCEPT_RESET -> CreateOptionsRewrite.rewrite(sql,CreateOptionsRewrite.Option.AUTO_INCREMENT,true);
            case INTEGER_WIDTH_ACCEPT_LEGACY -> IntegerWidths.normalize(sql,true);
            case TRUNCATE_ACCEPT_DDL -> TruncateRewrite.preview(sql,true);
            case RM_PARENTHESIS -> current==Form.SELECT?PredicateParentheses.remove(sql):WriteWhereRewrite.apply(sql,false);
        };
    }
}
