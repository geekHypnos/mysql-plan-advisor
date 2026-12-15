package advisor.cli;

import advisor.core.IndexCandidate;
import advisor.internal.IndexEvidence;
import advisor.workload.PtDigestReader.*;
import advisor.workload.WorkloadRanking;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.*;
import java.util.*;
import static advisor.cli.WorkloadOnline.JSON;

/** One target per invocation. Only structured, physical evidence enters this reducer. */
final class WorkloadIndexSummary {
    private final String db;
    private record Part(String column,Integer prefix){}
    private record Key(String table,List<Part> parts){}
    private record Source(String checksum,IndexCandidate.Source owner,String status,String ref){}
    private record Observation(Key key,Source source,Set<String> uses){}
    private final List<Observation> observations=new ArrayList<>();
    private final Map<String,String> definitions=new HashMap<>(),reasons=new HashMap<>();
    private final Set<String> changed=new HashSet<>();
    WorkloadIndexSummary(String db){this.db=db;}

    private static Key key(String table,List<String> columns,Map<String,Integer> prefixes){
        return new Key(table,columns.stream().map(c->new Part(c,prefixes.get(c))).toList());
    }
    /** Populated on the JDBC worker, consumed only after its successful return. */
    static final class Capture {
        final IndexEvidence.Batch facts=new IndexEvidence.Batch();
        final Map<Key,String> actions=new HashMap<>();
        void action(IndexCandidate candidate,int table,int action){
            actions.put(key(candidate.table(),candidate.columns(),candidate.prefixLengths()),
                    "/catalogIndexAdvice/tables/"+table+"/actions/"+action);
        }
    }
    void gap(String checksum,String code){reasons.put(checksum,code);}
    void accept(String checksum,List<IndexEvidence> facts){accept(checksum,facts,null);}
    private void remember(String name,String signature){
        if(signature==null)return;
        String table=name.contains(".")?name:db+"."+name;
        String old=definitions.putIfAbsent(table,signature);
        if(old!=null&&!old.equals(signature))changed.add(table);
    }
    void accept(String checksum,List<IndexEvidence> facts,Capture capture){
        if(facts instanceof IndexEvidence.Batch batch)batch.definitions.forEach(this::remember);
        for(var e:facts){
            String table=e.table().contains(".")?e.table():db+"."+e.table();
            remember(table,e.definition());
            var key=key(table,e.columns(),e.prefixes());
            String ref=capture==null?null:capture.actions.get(key);
            String status=e.status();
            if(!table.startsWith(db+".") || e.definition()==null ||
                    capture!=null && ref==null && status.equals("NEEDS_TEST"))status="COVERAGE_UNPROVEN";
            observations.add(new Observation(key,new Source(checksum,e.source(),status,Objects.toString(ref,"")),e.uses()));
        }
    }

    private static BigDecimal pct(BigDecimal value,BigDecimal total){
        return total.signum()==0?null:value.movePointRight(2).divide(total,2,RoundingMode.HALF_UP);
    }
    private static final class Group {
        final Key key;
        final Map<Source,Set<String>> sources=new LinkedHashMap<>();
        final Set<String> ids=new TreeSet<>(),all=new TreeSet<>();
        BigDecimal sourceSeconds=BigDecimal.ZERO;
        BigInteger sourceCalls=BigInteger.ZERO;
        BigInteger calls=BigInteger.ZERO;
        BigDecimal seconds=BigDecimal.ZERO;
        boolean overlap;
        Group(Key key){this.key=key;}
        void add(Source source,Set<String> uses,Template t){
            sources.computeIfAbsent(source,k->new TreeSet<>()).addAll(uses);
            if(all.add(t.checksum())){
                sourceSeconds=sourceSeconds.add(t.seconds());
                sourceCalls=sourceCalls.add(BigInteger.valueOf(t.calls()));
            }
            if(source.status.equals("NEEDS_TEST") && ids.add(t.checksum())){
                calls=calls.add(BigInteger.valueOf(t.calls()));
                seconds=seconds.add(t.seconds());
            }
        }
    }
    ObjectNode report(Digest digest,WorkloadRanking.Ranking ranking){
        var rows=new HashMap<String,WorkloadRanking.Row>();
        for(var row:ranking.rows())rows.put(row.template().checksum(),row);
        var groups=new LinkedHashMap<Key,Group>();
        var seen=new HashSet<String>();
        for(var obs:observations){
            var src=obs.source;
            var row=rows.get(src.checksum);
            if(row==null)continue;
            seen.add(src.checksum);
            if(changed.contains(obs.key.table))src=new Source(src.checksum,src.owner,"DEFINITION_CHANGED",src.ref);
            groups.computeIfAbsent(obs.key,Group::new).add(src,obs.uses,row.template());
        }
        for(var g:groups.values()){
            for(int n=1;n<g.key.parts.size();n++){
                var shorter=groups.get(new Key(g.key.table,g.key.parts.subList(0,n)));
                if(shorter!=null)shorter.overlap=g.overlap=true;
            }
        }
        var total=digest.classes().stream().map(Template::seconds).reduce(BigDecimal.ZERO,BigDecimal::add);
        var doc=JSON.createObjectNode().put("importedTemplates",digest.classes().size()).put("importedSeconds",total)
                .put("selectedTemplates",rows.size());
        var items=doc.putArray("groups");
        var union=new HashSet<String>();
        var order=Comparator.comparing((Group g)->g.ids.isEmpty())
                .thenComparing(g->g.seconds,Comparator.reverseOrder()).thenComparing(g->g.calls,Comparator.reverseOrder())
                .thenComparing(g->g.key.table).thenComparing(g->g.key.parts.toString());
        record Role(String checksum,IndexCandidate.Source owner){}
        var roles=new HashMap<Role,String>();
        for(var g:groups.values().stream().sorted(order).toList()){
            union.addAll(g.ids);
            var states=new TreeSet<String>();
            String id="K"+(items.size()+1);
            var item=items.addObject().put("id",id).put("executed",false)
                    .put("experimentStatus","NOT_TESTED").put("calls",g.calls).put("totalSeconds",g.seconds)
                    .put("sharePct",pct(g.seconds,total));
            item.set("checksums",JSON.valueToTree(g.ids));
            item.putObject("sourceTotals").put("templates",g.all.size()).put("seconds",g.sourceSeconds)
                    .put("calls",g.sourceCalls).set("checksums",JSON.valueToTree(g.all));
            if(g.overlap)item.put("relation","POSSIBLE_PREFIX_OVERLAP");
            var sources=item.putArray("sources");
            for(var entry:g.sources.entrySet()){
                var s=entry.getKey();states.add(s.status);
                String role=roles.computeIfAbsent(new Role(s.checksum,s.owner),ignored->"R"+(roles.size()+1));
                sources.addObject().put("roleId",role).put("checksum",s.checksum).put("queryBlock",s.owner.queryBlock())
                        .put("status",s.status).put("evidenceRef","/items/"+(rows.get(s.checksum).rank()-1)+s.ref)
                        .set("uses",JSON.valueToTree(entry.getValue()));
            }
            item.put("status",states.size()==1?states.first():"MIXED");
        }
        var gaps=doc.putArray("gaps");
        BigDecimal seconds=BigDecimal.ZERO;
        for(var t:digest.classes()){
            if(union.contains(t.checksum()))seconds=seconds.add(t.seconds());
            if(!seen.contains(t.checksum()))gaps.addObject().put("checksum",t.checksum()).put("reasonCode",
                    rows.containsKey(t.checksum())?reasons.getOrDefault(t.checksum(),"NO_CANDIDATE"):"NOT_SELECTED");
        }
        doc.putObject("needsTestCoverage").put("templates",union.size()).put("seconds",seconds)
                .put("templatePct",pct(BigDecimal.valueOf(union.size()),BigDecimal.valueOf(digest.classes().size())))
                .put("secondsPct",pct(seconds,total));
        return doc;
    }
}
