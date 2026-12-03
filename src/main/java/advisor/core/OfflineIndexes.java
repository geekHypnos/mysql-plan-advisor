package advisor.core;

import java.util.*;
import net.sf.jsqlparser.schema.Column;

/** Schema-free suggestions never enter the metadata-backed IndexAdvisor or an executor. */
final class OfflineIndexes {
    private record Key(String table,String foldedColumn){}
    private final String sql;
    private final Map<Key,List<Evidence>> uses=new LinkedHashMap<>();
    private final Map<Key,String> spelling=new HashMap<>();

    private OfflineIndexes(String sql){this.sql=sql;}
    static List<OfflineIndexHint> inspect(String sql){
        return inspect(sql,SelectGuard.parseForIndexHints(sql));
    }
    static List<OfflineIndexHint> inspectMutation(String sql){return inspect(sql,MutationIndexSources.blocks(sql,false));}
    private static List<OfflineIndexHint> inspect(String sql,List<ParsedQuery> blocks){
        var report=new OfflineIndexes(sql);
        for(var query:blocks)report.block(ColumnResolver.inspectSources(query));
        return report.hints();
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
            if(p.conjunctive())for(var part:IndexPredicate.parts(p.expression())){
                var c=part.column();var owner=local(refs.get(c));
                if(owner==null || p.lookupSide()!=null && !p.lookupSide().contains(owner))continue;
                if(part.peer()!=null){
                    var peer=local(refs.get(part.peer()));
                    if(peer==null || peer.equals(owner))continue;
                }
                usable=true;
                if(!filter || part.equality() || ranges.add(owner))
                    add(c,owner,(filter?"where_":"join_")+(part.equality()?"equality":"range"));
            }
            if(filter && !usable)ignored.add(p.block());
        }
        for(var suffix:facts.indexSuffixes(refs,ref->local(ref)!=null)){
            var c=suffix.column();var ref=refs.get(c);
            if(ref==null)continue;
            int id=ref.block();
            boolean group=suffix.clause()==QueryFacts.Clause.GROUP;
            if(ignored.contains(id) || !group && !where.contains(id))continue;
            var owner=local(refs.get(c));
            if(owner!=null)add(c,owner,group?"group_key":"order_key");
        }
    }
    private List<OfflineIndexHint> hints(){
        var hints=new ArrayList<OfflineIndexHint>();
        uses.forEach((k,ev)->{
            String column=spelling.get(k);
            String ddl="ALTER TABLE "+VisibleColumns.quotedName(k.table.split("\\."))+" ADD INDEX ("+VisibleColumns.quote(column)+")";
            hints.add(new OfflineIndexHint(k.table,column,"SCHEMA_UNVERIFIED",ev,ddl,
                    "只由 SQL 推得可能的单列索引；须确认当前会话的持久表、列类型/键宽、已有索引和选择性，在隔离库比较计划与写入成本。"));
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
        if(owner!=null && (lookup==null || lookup.contains(owner)))add(ref.node(),owner,"join_using");
    }
    private void add(Column c,QueryFacts.Owner owner,String role){
        var key=new Key(owner.table(),c.getColumnName().toLowerCase(Locale.ROOT));
        spelling.putIfAbsent(key,c.getColumnName());
        var span=OfflineInput.fragment(sql,c).span();
        var evidence=Evidence.sql(span,role,sql.substring(span.start(),span.end()),"sql");
        var evidenceList=uses.computeIfAbsent(key,k->new ArrayList<>());
        if(evidenceList.isEmpty() || !evidenceList.getLast().equals(evidence))evidenceList.add(evidence);
    }
}
