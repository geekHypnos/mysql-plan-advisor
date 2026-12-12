package advisor.core;

import java.util.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.IsBooleanExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;

/** Schema-free suggestions never enter the metadata-backed IndexAdvisor or an executor. */
final class OfflineIndexes {
    private record Key(String table,String foldedColumn){}
    private final String sql;
    private final boolean fixedNoEnv;
    private final Map<Key,Set<String>> fixedTargets=new HashMap<>();
    private final Map<Key,MysqlAdvisor.FixedIndexReference> joinReferences=new LinkedHashMap<>();
    private final Map<Key,List<Evidence>> uses=new LinkedHashMap<>();
    private final Map<Key,Set<IndexCandidate.Source>> sources=new HashMap<>();
    private final Set<AnalysisReport.IndexSuffixOmission> omissions=new LinkedHashSet<>();
    private final Map<Key,String> spelling=new HashMap<>();

    private OfflineIndexes(String sql,boolean fixedNoEnv){this.sql=sql;this.fixedNoEnv=fixedNoEnv;}
    static MysqlAdvisor.OfflineIndexReview review(String sql,boolean mutation,boolean fixedNoEnv){
        var blocks=mutation?MutationIndexSources.blocks(sql,false):SelectGuard.parseForIndexHints(sql);
        var report=new OfflineIndexes(sql,fixedNoEnv);
        report.block(ColumnResolver.inspectSources(blocks));
        var hints=report.hints();
        for(var h:hints)for(var target:h.fixedReferenceTargets())
            report.joinReferences.remove(new Key(target,h.column().toLowerCase(Locale.ROOT)));
        return new MysqlAdvisor.OfflineIndexReview(hints,List.copyOf(report.omissions),List.copyOf(report.joinReferences.values()));
    }
    private void block(QueryFacts facts){
        var refs=facts.bindings();
        for(var k:facts.usingKeys()){
            using(k.left(),k.lookupSide());using(k.right(),k.lookupSide());
        }
        var ranges=new HashSet<QueryFacts.Owner>();
        var where=new HashSet<Integer>();var ignored=new HashSet<Integer>();
        for(var p:facts.predicates()){
            boolean filter=p.origin()==QueryFacts.Origin.WHERE;
            if(filter)where.add(p.block());
            boolean usable=false;
            var pair=IndexPredicate.membership(p);
            if(pair!=null){
                var left=pair.outer();var right=pair.inner();
                var outerKey=local(refs.get(left));var innerKey=local(refs.get(right));
                if(outerKey!=null && innerKey!=null && outerKey.block()!=innerKey.block()){
                    add(left,outerKey,"membership_outer");add(right,innerKey,"membership_inner");usable=true;
                }
            }
            if(p.conjunctive())for(var part:IndexPredicate.offlineParts(p.expression(),fixedNoEnv)){
                var c=part.column();var owner=local(refs.get(c));
                if(owner==null)continue;
                if(part.peer()!=null){
                    var peer=local(refs.get(part.peer()));
                    if(peer==null || peer.equals(owner))continue;
                    if(fixedNoEnv && !filter)reference(c,display(c,owner));
                }
                if(p.lookupSide()!=null && !p.lookupSide().contains(owner))continue;
                usable=true;
                // SOAR emits separate schema-free hints for truth tests and the first range.
                // This policy does not establish that a truth test fixes a key for ordering.
                boolean truthTest=p.expression() instanceof IsBooleanExpression;
                String role=part.equality()?"equality":"range";
                if(truthTest)role="truth_test";
                if(fixedNoEnv && p.expression() instanceof Between)
                    role="between_heuristic";
                if(fixedNoEnv && part.values().stream().anyMatch(NullValue.class::isInstance))
                    role="null_tuple_heuristic";
                if(p.expression() instanceof LikeExpression l){
                    if(l.isNot())role="not_like_heuristic";
                    else if(LikePrefix.of(l)!=LikePrefix.FIXED)role="like_heuristic";
                }
                if(!filter || truthTest || part.equality() || ranges.add(owner))
                    add(c,owner,(filter?"where_":"join_")+role,!filter||part.peer()==null);
            }
            if(filter && !usable)ignored.add(p.block());
        }
        for(var suffix:facts.indexSuffixes(refs,ref->local(ref)!=null,omissions::add)){
            var c=suffix.column();var ref=refs.get(c);
            if(ref==null)continue;
            int id=ref.block();
            boolean group=suffix.clause()==QueryFacts.Clause.GROUP;
            var owner=local(ref);
            String reason=ignored.contains(id)?"UNUSABLE_WHERE_PREDICATE":
                    !group && !where.contains(id)?"ORDER_WITHOUT_WHERE":
                    fixedNoEnv && !owner.table().contains(".") && (c.getTable()==null || c.getTable().getName()==null)?"NO_DEFAULT_SCHEMA_FOR_COLUMN":null;
            if(reason!=null){omissions.add(new AnalysisReport.IndexSuffixOmission(id,suffix.clause().name(),reason));continue;}
            if(owner!=null)add(c,owner,group?"group_key":"order_key");
        }
    }
    private List<OfflineIndexHint> hints(){
        var hints=new ArrayList<OfflineIndexHint>();
        uses.forEach((k,ev)->{
            String column=spelling.get(k);
            String ddl="ALTER TABLE "+VisibleColumns.quotedName(k.table.split("\\."))+" ADD INDEX ("+VisibleColumns.quote(column)+")";
            String note=ev.stream().anyMatch(e->e.metric().endsWith("_like_heuristic"))
                    ?"该模式仅命中 SOAR 的 LIKE/NOT LIKE 启发式，不代表存在可用的索引范围。":"";
            if(ev.stream().anyMatch(e->e.metric().endsWith("_between_heuristic")))
                note+="固定版按 BETWEEN 范围形态给出启发式提示，不证明上下界能筛得任何行。";
            if(ev.stream().anyMatch(e->e.metric().endsWith("_null_tuple_heuristic")))
                note+="固定版启发式按 IN 元素数计入 NULL，不代表 NULL 能匹配行或形成有效查找。";
            var targets=List.copyOf(fixedTargets.getOrDefault(k,Set.of()));
            if(targets.stream().anyMatch(t->!t.equals(k.table)))note+="固定版无默认库时保留列的表别名；本预览使用 FROM 中的表名，不把别名当作 DDL 目标。";
            hints.add(new OfflineIndexHint(k.table,column,"SCHEMA_UNVERIFIED",ev,ddl,
                    note+"只由 SQL 推得可能的单列索引；须确认当前会话的持久表、列类型/键宽、已有索引和选择性，在隔离库比较计划与写入成本。",targets,List.copyOf(sources.get(k))));
        });
        return List.copyOf(hints);
    }
    private static QueryFacts.Owner local(QueryFacts.Ref r){
        if(r==null || r.status()!=QueryFacts.Status.SOURCE_ONLY || r.owner()==null || r.owner().block()!=r.block())return null;
        String table=r.owner().table();
        if(table.equalsIgnoreCase("dual") || r.node().getColumnName().length()>64 ||
                Arrays.stream(table.split("\\.")).anyMatch(s->s.length()>64))return null;
        return r.owner();
    }
    private void using(QueryFacts.Ref ref,QueryScope.Output lookup){
        var owner=local(ref);
        if(fixedNoEnv && owner!=null)reference(ref.node(),owner.table());
        if(owner!=null && (lookup==null || lookup.contains(owner)))add(ref.node(),owner,"join_using");
    }
    private String display(Column c,QueryFacts.Owner owner){
        if(!owner.table().contains("."))return c.getTable()==null?null:c.getTable().getName();
        return owner.table();
    }
    private void reference(Column c,String display){
        if(display==null||display.isEmpty())return;
        joinReferences.computeIfAbsent(new Key(display,c.getColumnName().toLowerCase(Locale.ROOT)),k->
                new MysqlAdvisor.FixedIndexReference(display,c.getColumnName(),OfflineInput.fragment(sql,c).span()));
    }
    private void add(Column c,QueryFacts.Owner owner,String role){add(c,owner,role,true);}
    private void add(Column c,QueryFacts.Owner owner,String role,boolean fixedMatch){
        var key=new Key(owner.table(),c.getColumnName().toLowerCase(Locale.ROOT));
        String displayTarget=owner.table();
        if(fixedNoEnv && !owner.table().contains(".")){
            // Empty default database: upstream cannot complete an unqualified column from this table.
            if(c.getTable()==null || c.getTable().getName()==null || c.getTable().getName().isEmpty())return;
            displayTarget=c.getTable().getName();
        }
        if(fixedNoEnv && fixedMatch)fixedTargets.computeIfAbsent(key,k->new LinkedHashSet<>()).add(displayTarget);
        sources.computeIfAbsent(key,k->new LinkedHashSet<>()).add(new IndexCandidate.Source(owner.block(),owner.alias()));
        spelling.putIfAbsent(key,c.getColumnName());
        var span=OfflineInput.fragment(sql,c).span();
        var evidence=Evidence.sql(span,role,sql.substring(span.start(),span.end()),"sql");
        var evidenceList=uses.computeIfAbsent(key,k->new ArrayList<>());
        if(evidenceList.isEmpty() || !evidenceList.getLast().equals(evidence))evidenceList.add(evidence);
    }
}
