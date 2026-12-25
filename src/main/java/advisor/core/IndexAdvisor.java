package advisor.core;

import java.util.*;
import advisor.internal.IndexEvidence;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** Candidate construction uses bound column identities, never column-name inference. */
final class IndexAdvisor {
    private static final int MAX_CANDIDATES=3;
    private static final Set<String> TYPES=Set.of("tinyint","smallint","mediumint","int","bigint",
        "decimal","float","double","date","datetime","timestamp","time","year","enum","set","bit","char","varchar","binary","varbinary");
    private static final Set<String> STRINGS=Set.of("char","varchar","binary","varbinary");
    private static final Set<String> LOBS=Set.of("tinyblob","blob","mediumblob","longblob","tinytext","text","mediumtext","longtext");
    private static boolean stringType(String type){return STRINGS.contains(type) || LOBS.contains(type);}
    private static final Set<String> NUMERIC=Set.of("tinyint","smallint","mediumint","int","bigint","decimal","float","double");
    private enum Role { EQUALITY, RANGE, GROUP_OR_ORDER }
    private record Bound(QueryFacts.Owner owner,String name,String type,MetadataReader.TextDomain text,boolean nullable){}
    private final IdentityHashMap<Column,Bound> bound=new IdentityHashMap<>();
    // The fixed advisor builds a separate composite key per join edge, then filters.
    // Preserve physical binding, query block and alias even for a self join.
    private record Access(QueryFacts.Owner owner,int joinId){}
    // Bound outer values may supply an equality parameter, never an index target.
    private final Map<Column,Bound> parameters=new IdentityHashMap<>();
    private final Map<QueryFacts.Owner,Integer> firstEdge=new HashMap<>();
    private Map<Access,Set<String>> joinColumns;
    private final Map<Access,EnumMap<Role,List<String>>> buckets=new LinkedHashMap<>();
    private final Map<Column,Bound> derivedPeers=new IdentityHashMap<>();
    private final Set<Bound> derivedLookups=new LinkedHashSet<>();
    private final Set<Bound> fixed=new HashSet<>();
    private final Map<QueryFacts.Owner,Set<String>> sortKeys=new HashMap<>();
    private final Set<AnalysisReport.IndexSuffixOmission> omissions=new LinkedHashSet<>();
    List<AnalysisReport.IndexSuffixOmission> omissions(){return List.copyOf(omissions);}
    private final MetadataReader metadata;

    // Display-only keys must never enter sampling, physical candidate limits or replacement plans.
    // Preserve the AST encounter order across aliases; per-owner buckets lose
    // interleaving, e.g. x.a=y.b AND x.c=y.a must display (a,b,c), not (a,c,b).
    private record Operand(Access access,Role role,String name,boolean preserved){}
    private List<Operand> displayOperands;
    private Set<Integer> rootBlocks=Set.of();
    private final Map<Access,List<QueryFacts.Owner>> displayOwners=new HashMap<>();
    private IndexAdvisor(MetadataReader metadata){this.metadata=metadata;}
    private IndexAdvisor(QueryFacts facts,MetadataReader metadata){
        this(metadata);
        rootBlocks=facts.rootBlocks();
        for(var r:facts.refs()){
            if(r.owner()!=null && r.block()!=r.owner().block()){
                var param=metadata.boundColumn(r);
                if(param!=null)parameters.put(r.node(),new Bound(r.owner(),param.name(),param.type(),param.text(),true));
                continue;
            }
            var col=resolve(r);
            if(col!=null)bound.put(r.node(),col);
        }
    }
    private Bound resolve(QueryFacts.Ref ref){
        var col=metadata.boundColumn(ref);
        if(col==null || ref.block()!=ref.owner().block())return null;
        return new Bound(ref.owner(),col.name(),col.type(),col.text(),
                metadata.nullableColumns().getOrDefault(ref.owner().table(),Set.of()).contains(col.name()));
    }
    static List<IndexCandidate> suggest(QueryFacts facts,MetadataReader metadata){
        return suggest(facts,metadata,AnalyzeOptions.DEFAULT);
    }
    static List<IndexCandidate> suggest(QueryFacts facts,MetadataReader metadata,AnalyzeOptions options){
        return prepare(facts,metadata,options).candidates(options,Map.of(),0);
    }
    static IndexAdvisor prepare(QueryFacts facts,MetadataReader metadata,AnalyzeOptions options){
        return prepare(facts,metadata,options,false);
    }
    static IndexAdvisor prepare(QueryFacts facts,MetadataReader metadata,AnalyzeOptions options,boolean capture){
        var advisor=new IndexAdvisor(facts,metadata);
        if(capture)advisor.joinColumns=new HashMap<>();
        if(options.fixedSortPolicy())advisor.displayOperands=new ArrayList<>();
        if(options.fixedSortPolicy())facts.derivedPeers().forEach((node,ref)->advisor.derivedPeers.put(node,advisor.resolve(ref)));
        for(var k:facts.usingKeys()){
            var l=advisor.resolve(k.left());var r=advisor.resolve(k.right());
            if(l==null || r==null)continue;
            int edge=k.joinId();
            if(k.lookupSide()==null || k.lookupSide().contains(l.owner))advisor.peer(l,r,Role.EQUALITY,edge);
            else if(options.fixedSortPolicy())advisor.referencePeer(l,r,edge);
            if(k.lookupSide()==null || k.lookupSide().contains(r.owner))advisor.peer(r,l,Role.EQUALITY,edge);
            else if(options.fixedSortPolicy())advisor.referencePeer(r,l,edge);
        }
        var ignored=new HashSet<Integer>();var filtered=new HashSet<Integer>();
        for(var p:facts.predicates()){
            boolean usable=p.conjunctive() && advisor.predicate(p,options.fixedSortPolicy());
            if(p.origin()==QueryFacts.Origin.WHERE){filtered.add(p.block());if(!usable)ignored.add(p.block());}
        }
        for(var key:facts.indexSuffixes(facts.bindings(),r->advisor.eligible(advisor.bound.get(r.node()),Role.GROUP_OR_ORDER),advisor.omissions::add)){
            var col=advisor.bound.get(key.column());
            int block=col.owner.block();
            String reason=ignored.contains(block)?"UNUSABLE_WHERE_PREDICATE":
                    options.fixedSortPolicy() && key.clause()==QueryFacts.Clause.ORDER && !filtered.contains(block)?"ORDER_WITHOUT_WHERE":null;
            if(reason!=null){advisor.omissions.add(new AnalysisReport.IndexSuffixOmission(block,key.clause().name(),reason));continue;}
            advisor.add(col,Role.GROUP_OR_ORDER,0);
            if(key.clause()==QueryFacts.Clause.ORDER && !advisor.fixed.contains(col))
                advisor.sortKeys.computeIfAbsent(col.owner,k->new LinkedHashSet<>()).add(col.name);
        }
        if(options.fixedSortPolicy()){
            var grouped=new LinkedHashMap<QueryFacts.Owner,List<Bound>>();
            for(var ref:facts.derivedGroups())grouped.computeIfAbsent(ref.owner(),k->new ArrayList<>()).add(advisor.resolve(ref));
            grouped.forEach((owner,cols)->{
                if(!ignored.contains(owner.block()) && cols.stream().allMatch(c->advisor.eligible(c,Role.GROUP_OR_ORDER)))
                    cols.forEach(c->advisor.add(c,Role.GROUP_OR_ORDER,0));
            });
        }
        return advisor;
    }
    Map<String,Set<String>> filterColumns(){
        var needed=new TreeMap<String,Set<String>>();
        buckets.forEach((access,parts)->parts.forEach((role,cols)->{
            if(role!=Role.GROUP_OR_ORDER)needed.computeIfAbsent(access.owner.table(),k->new TreeSet<>()).addAll(cols);
        }));
        for(var col:derivedLookups)needed.computeIfAbsent(col.owner.table(),k->new TreeSet<>()).add(col.name);
        return needed;
    }
    private boolean predicate(QueryFacts.Predicate p,boolean fixedPolicy){
        int edge=p.joinId();
        var e=p.expression();var lookup=p.lookupSide();boolean usable=false;
        // Fixed-policy range advice for a scalar average. Do not promote a
        // correlated input or the inner aggregate column to a lookup key.
        if(fixedPolicy && p.origin()==QueryFacts.Origin.WHERE && e instanceof GreaterThan gt &&
                gt.getLeftExpression() instanceof Column c && gt.getRightExpression() instanceof ParenthesedSelect sub &&
                sub.getSelect() instanceof PlainSelect q && q.getFromItem() instanceof net.sf.jsqlparser.schema.Table &&
                SelectGuard.list(q.getJoins()).isEmpty() && q.getWhere()==null && q.getGroupBy()==null &&
                q.getHaving()==null && q.getLimit()==null && q.getOrderByElements()==null &&
                q.getSelectItems().size()==1 && q.getSelectItem(0).getExpression() instanceof Function f &&
                "AVG".equalsIgnoreCase(f.getName()) && f.getParameters()!=null && f.getParameters().size()==1 &&
                f.getParameters().getFirst() instanceof Column arg){
            var outer=bound.get(c);var inner=bound.get(arg);
            if(outer!=null && inner!=null && outer.owner.block()==p.block() && inner.owner.block()!=p.block() &&
                    arg.getTable()==null && NUMERIC.contains(outer.type) && NUMERIC.contains(inner.type))
                return add(outer,Role.RANGE,0);
        }
        var pair=IndexPredicate.membership(p);
        if(pair!=null && !fixedPolicy){
            var outer=bound.get(pair.outer());var inner=bound.get(pair.inner());
            if(outer!=null && inner!=null && outer.owner.block()!=inner.owner.block()){
                usable|=peer(outer,inner,Role.EQUALITY,0);
                usable|=peer(inner,outer,Role.EQUALITY,0);
            }
        }
        for(var part:IndexPredicate.parts(e)){
            var col=bound.get(part.column());if(col==null)continue;
            if(lookup!=null && !lookup.contains(col.owner)){
                if(fixedPolicy && part.equality() && part.peer()!=null)
                    referencePeer(col,bound.get(part.peer()),edge);
                continue;
            }
            var role=part.equality()?Role.EQUALITY:Role.RANGE;
            if(e instanceof IsBooleanExpression){
                if(NUMERIC.contains(col.type) || "bit".equals(col.type))usable|=add(col,Role.RANGE,edge);
                continue; // Never treat the truth test as a fixed key for ordering.
            }
            if(e instanceof IsNullExpression || e instanceof CosineSimilarity && part.values().isEmpty() && part.peer()==null){
                if(col.nullable){
                    usable|=add(col,role,edge);
                    if(role==Role.EQUALITY && p.origin()==QueryFacts.Origin.WHERE)fixed.add(col);
                }
                continue;
            }
            if(IndexWidth.packedLabel(col.type) && !(e instanceof InExpression) && role==Role.RANGE)continue;
            if(e instanceof LikeExpression && !stringType(col.type))continue;
            if(part.peer()!=null){
                if(edge==0 && role==Role.EQUALITY && parameters.containsKey(part.peer())){
                    usable|=peer(col,parameters.get(part.peer()),role,0);
                    continue;
                }
                var projected=derivedPeers.get(part.peer());
                if(projected!=null && p.origin()==QueryFacts.Origin.JOIN_ON && role==Role.EQUALITY
                        && compatible(col,projected) && eligible(col,role)){
                    // Independent lookup on the real operand. Do not push a key through LIMIT.
                    derivedLookups.add(col);usable=true;
                }else usable|=peer(col,bound.get(part.peer()),role,edge);
            }else if(part.values().stream().allMatch(v->literal(col,v))){
                usable|=add(col,role,edge);
                if(role==Role.EQUALITY && p.origin()==QueryFacts.Origin.WHERE && part.values().size()==1 &&
                        part.values().getFirst() instanceof Expression v &&
                        SqlRules.fixesKey(new MetadataReader.BoundColumn(col.name,col.type,col.text),v))fixed.add(col);
            }
        }
        return usable;
    }
    private void referencePeer(Bound col,Bound other,int edge){
        if(other==null || !compatible(col,other))return;
        if(eligible(col,Role.EQUALITY))
            displayOperands.add(new Operand(new Access(col.owner,edge),Role.EQUALITY,col.name,true));
    }
    AnalysisReport.FixedIndexView fixedReferences(AnalyzeOptions options,List<IndexCandidate> physical){
        if(displayOperands==null || !options.fixedSortPolicy())return null;
        record Display(String table,int edge){}
        var targets=new LinkedHashMap<Display,Access>();
        boolean grouped=false;
        for(var part:displayOperands){
            var access=part.access;
            var first=targets.putIfAbsent(new Display(access.owner.table(),access.joinId),access);
            if(first!=null && !first.equals(access))grouped=true;
        }
        // A grouped reference replaces the whole comparison view, including
        // preserved sides. Never append separate preserved keys in that case.
        grouped &= derivedLookups.isEmpty() && displayOperands.stream()
                .allMatch(p->rootBlocks.contains(p.access.owner.block()));
        var view=new IndexAdvisor(metadata);
        for(var part:displayOperands){
            if(!grouped && !part.preserved)continue;
            var owner=part.access.owner;
            var target=grouped?targets.get(new Display(owner.table(),part.access.joinId)):part.access;
            var origins=view.displayOwners.computeIfAbsent(target,k->new ArrayList<>());
            if(!origins.contains(owner))origins.add(owner);
            view.buckets.computeIfAbsent(target,k->new EnumMap<>(Role.class))
                    .computeIfAbsent(part.role,k->new ArrayList<>()).add(part.name);
        }
        if(view.buckets.isEmpty())return null;
        var display=view.candidates(options,Map.of(),0);
        if(grouped)return display.equals(physical)?null:new AnalysisReport.FixedIndexView(false,display);
        var additional=display.stream().filter(k->physical.stream().noneMatch(p->p.table().equals(k.table())
                && p.columns().equals(k.columns()) && p.prefixLengths().equals(k.prefixLengths()))).toList();
        return additional.isEmpty()?null:new AnalysisReport.FixedIndexView(true,additional);
    }
    /** Fixed c12ae96 FindColumn reuses one result object. Observe its last-row
     * display convention, without changing any Bound or physical candidate. */
    AnalysisReport.FixedIndexView unionDisplay(java.sql.Connection db,QueryFacts facts,AnalyzeOptions options)
            throws java.sql.SQLException{
        if(!options.fixedSortPolicy() || rootBlocks.size()<2 || rootBlocks.size()!=facts.blockCount()
                || buckets.size()!=rootBlocks.size() || metadata.types().size()<2 || !metadata.warnings().isEmpty()
                || buckets.keySet().stream().anyMatch(k->k.joinId!=0)
                || buckets.values().stream().anyMatch(parts->parts.containsKey(Role.GROUP_OR_ORDER)))return null;
        // Explicit qualifiers (including aliases) take precedence. Do not reinterpret
        // joins, nested scopes, unknown columns, or incomplete dictionaries.
        for(var predicate:facts.predicates())for(var part:IndexPredicate.parts(predicate.expression())){
            if(part.column().getTable()!=null || !bound.containsKey(part.column()))return null;
        }
        var tables=new TreeSet<>(metadata.types().keySet());
        var names=new TreeSet<String>();
        buckets.values().forEach(parts->parts.values().forEach(names::addAll));
        var last=UnionDisplayOrder.read(db,tables,names,metadata.types());
        if(last.isEmpty())return null;
        var display=new IndexAdvisor(metadata);
        var targets=new LinkedHashMap<String,Access>();
        var bindings=new LinkedHashSet<AnalysisReport.DisplayBinding>();
        for(var entry:buckets.entrySet()){
            var owner=entry.getKey().owner;
            for(var part:entry.getValue().entrySet())for(var column:part.getValue()){
                var table=last.get(column);
                if(table==null || !metadata.indexes().containsKey(table))return null;
                var target=targets.computeIfAbsent(table,t->new Access(new QueryFacts.Owner(owner.block(),owner.alias(),t),0));
                display.buckets.computeIfAbsent(target,k->new EnumMap<>(Role.class))
                        .computeIfAbsent(part.getKey(),k->new ArrayList<>()).add(column);
                display.displayOwners.computeIfAbsent(target,k->new ArrayList<>()).add(owner);
                bindings.add(new AnalysisReport.DisplayBinding(owner.block(),owner.alias(),column,owner.table(),table));
            }
        }
        if(bindings.stream().allMatch(b->b.physicalTable().equals(b.displayTable())))return null;
        return new AnalysisReport.FixedIndexView(false,display.candidates(options,Map.of(),0),List.copyOf(bindings));
    }
    private boolean peer(Bound col,Bound right,Role role,int edge){
        return compatible(col,right) && add(col,role,edge,true);
    }
    private static boolean compatible(Bound col,Bound right){
        if(right==null || col.owner.equals(right.owner) || col.text.conflicts(right.text))return false;
        if((IndexWidth.packed(col.type) || IndexWidth.packed(right.type)) &&
                !(col.owner.table().equals(right.owner.table()) && col.name.equals(right.name)))return false;
        return !(stringType(col.type) && NUMERIC.contains(right.type));
    }
    private static boolean literal(Bound col,Object value){
        // A string column compared numerically cannot use its string ordering for lookup.
        if(IndexWidth.packedLabel(col.type))return value instanceof StringValue;
        if(col.type.equals("bit"))return value instanceof LongValue n && n.getBigIntegerValue().signum()>=0 && n.getBigIntegerValue().bitLength()<=64;
        if(value instanceof StringValue || value instanceof LongValue && !stringType(col.type))return true;
        // Extended literal shapes are admitted only for numerical columns. Do not
        // suggest a text, temporal or packed-key lookup on the basis of a numeric cast.
        return NUMERIC.contains(col.type) && ComparisonLiteral.of(value)!=null;
    }
    private boolean eligible(Bound col,Role role){
        if(col==null || !metadata.indexes().containsKey(col.owner.table()))return false;
        if(LOBS.contains(col.type))return role!=Role.GROUP_OR_ORDER && metadata.widths().getOrDefault(col.owner.table(),Map.of())
                .getOrDefault(col.name,IndexWidth.UNKNOWN).bytes()>0;
        return TYPES.contains(col.type);
    }
    private boolean add(Bound col,Role role,int edge){
        return add(col,role,edge,false);
    }
    private boolean add(Bound col,Role role,int edge,boolean join){
        if(!eligible(col,role))return false;
        // Default policy keeps local filters with the first lookup. Subsequent
        // edges need their own key: their peer may not yet be available.
        if(edge!=0 && displayOperands==null){
            Integer first=firstEdge.putIfAbsent(col.owner,edge);
            if(first==null || first==edge)edge=0;
        }
        var access=new Access(col.owner,edge);
        if(join && joinColumns!=null)joinColumns.computeIfAbsent(access,k->new HashSet<>()).add(col.name);
        if(displayOperands!=null)displayOperands.add(new Operand(access,role,col.name,false));
        buckets.computeIfAbsent(access,k->new EnumMap<>(Role.class)).computeIfAbsent(role,k->new ArrayList<>()).add(col.name);
        return true;
    }
    // In a filtered inner self-join either alias can drive the lookup. Preserve
    // its constant prefix, then append only that alias's own edge columns.
    // Keep the original buckets intact for display and later sampling passes.
    private Map<Access,List<String>> selfJoinKeys(AnalyzeOptions options,Map<String,Map<String,Double>> scores,double minPercent){
        if(!options.fixedSortPolicy() || fixed.isEmpty() || options.maxIndexColumns()<2)return Map.of();
        record Edge(int block,int id){}
        var edges=new LinkedHashMap<Edge,List<Access>>();
        var uses=new HashMap<QueryFacts.Owner,Integer>();
        for(var a:buckets.keySet())if(a.joinId!=0){
            edges.computeIfAbsent(new Edge(a.owner.block(),a.joinId),k->new ArrayList<>()).add(a);
            uses.merge(a.owner,1,Integer::sum);
        }
        var constants=new HashMap<QueryFacts.Owner,Set<String>>();
        for(var col:fixed)constants.computeIfAbsent(col.owner,k->new HashSet<>()).add(col.name);
        var result=new HashMap<Access,List<String>>();
        for(var pair:edges.values()){
            if(pair.size()!=2 || !pair.getFirst().owner.table().equals(pair.getLast().owner.table()))continue;
            var table=pair.getFirst().owner.table();
            var measured=scores.getOrDefault(table,Map.of());
            var combined=new HashMap<Access,List<String>>();
            for(var access:pair){
                var filter=buckets.get(new Access(access.owner,0));
                var join=buckets.get(access);
                if(uses.get(access.owner)!=1 || filter==null || filter.size()!=1 || join.size()!=1
                        || !filter.containsKey(Role.EQUALITY) || !join.containsKey(Role.EQUALITY))break;
                var prefix=filter.get(Role.EQUALITY);
                if(!constants.getOrDefault(access.owner,Set.of()).containsAll(prefix))break;
                var ordered=new LinkedHashMap<String,Role>();
                for(var part:List.of(prefix,join.get(Role.EQUALITY)))
                    for(var name:ranked(part,Role.EQUALITY,measured))ordered.put(name,Role.EQUALITY);
                if(ordered.size()>options.maxIndexColumns() || ordered.keySet().stream()
                        .anyMatch(name->measured.containsKey(name) && measured.get(name)<minPercent))break;
                var key=fit(table,ordered,options);
                if(key==null || key.columns().size()!=ordered.size() || !key.prefixLengths().isEmpty())break;
                combined.put(access,key.columns());
            }
            if(combined.size()==2)result.putAll(combined);
        }
        return result;
    }
    List<IndexCandidate> candidates(AnalyzeOptions options,Map<String,Map<String,Double>> scores,double minPercent){
        return candidates(options,scores,minPercent,null);
    }
    List<IndexCandidate> candidates(AnalyzeOptions options,Map<String,Map<String,Double>> scores,double minPercent,
                                    List<IndexEvidence> evidence){
        if(options.maxIndexColumns()==0)return List.of();
        if(evidence instanceof IndexEvidence.Batch batch)
            metadata.definitions().forEach((table,ddl)->batch.definitions.put(table,definitionHash(ddl)));
        var observed=evidence==null?null:new ArrayList<IndexEvidence>();
        record Definition(String table,List<String> columns,Map<String,Integer> prefixLengths){}
        var definitions=new LinkedHashMap<Definition,IndexCandidate>();
        var sources=new HashMap<Definition,List<IndexCandidate.Source>>();
        var selfKeys=selfJoinKeys(options,scores,minPercent);
        var mergedFilters=new HashSet<Access>();
        for(var access:selfKeys.keySet())mergedFilters.add(new Access(access.owner,0));
        buckets.forEach((access,parts)->{
            if(mergedFilters.contains(access))return;
            var owner=access.owner;
            var ordered=new LinkedHashMap<String,Role>();
            if(selfKeys.containsKey(access))selfKeys.get(access).forEach(name->ordered.put(name,Role.EQUALITY));
            else parts.forEach((role,cols)->{
                var measured=scores.getOrDefault(owner.table(),Map.of());
                for(var col:ranked(cols,role,measured)){
                    var count=measured.get(col);
                    if(count!=null && count<minPercent){
                        if(role==Role.GROUP_OR_ORDER)break;
                        continue;
                    }
                    if(ordered.size()==options.maxIndexColumns())break;
                    if(ordered.putIfAbsent(col,role)==null && role==Role.RANGE)break;
                }
            });
            var candidate=fit(owner.table(),ordered,options);
            if(candidate==null)return;
            var ordering=access.joinId==0?coveredOrder(owner,candidate):Set.<String>of();
            boolean covered=metadata.indexes().get(owner.table()).stream().anyMatch(k->covers(k,candidate,ordering));
            if(evidence!=null){
                var uses=new TreeSet<String>();
                if(joinColumns!=null && !Collections.disjoint(candidate.columns(),joinColumns.getOrDefault(access,Set.of())))uses.add("JOIN");
                for(String col:candidate.columns()){
                    var role=ordered.get(col);
                    if(role==Role.GROUP_OR_ORDER)
                        uses.add(sortKeys.getOrDefault(owner,Set.of()).contains(col)?"ORDER":"GROUP");
                    else uses.add(role.name());
                }
                observe(observed,candidate,owner,uses,covered);
            }
            if(covered)return;
            var key=new Definition(candidate.table(),candidate.columns(),candidate.prefixLengths());
            definitions.putIfAbsent(key,candidate);
            var refs=sources.computeIfAbsent(key,k->new ArrayList<>());
            for(var origin:displayOwners.getOrDefault(access,List.of(owner))){
                var source=new IndexCandidate.Source(origin.block(),origin.alias());
                if(!refs.contains(source))refs.add(source);
            }
        });
        for(var col:derivedLookups){
            var owner=col.owner;
            var score=scores.getOrDefault(owner.table(),Map.of()).get(col.name);
            if(score!=null && score<minPercent)continue;
            var candidate=fit(owner.table(),Map.of(col.name,Role.EQUALITY),options);
            if(candidate==null)continue;
            boolean covered=metadata.indexes().get(owner.table()).stream().anyMatch(k->covers(k,candidate,Set.of()));
            if(evidence!=null)observe(observed,candidate,owner,Set.of("JOIN"),covered);
            if(covered)continue;
            var key=new Definition(candidate.table(),candidate.columns(),candidate.prefixLengths());
            definitions.putIfAbsent(key,candidate);
            var source=new IndexCandidate.Source(owner.block(),owner.alias());
            var refs=sources.computeIfAbsent(key,k->new ArrayList<>());
            if(!refs.contains(source))refs.add(source);
        }
        long independent=derivedLookups.size()+buckets.keySet().stream().filter(a->a.joinId!=0).count();
        var result=definitions.entrySet().stream().map(e->{
            var c=e.getValue();
            return new IndexCandidate(c.table(),c.columns(),c.reason(),c.validation(),c.prefixLengths(),sources.get(e.getKey()));
        }).sorted(Comparator.comparing(IndexCandidate::table).thenComparing(c->String.join(",",c.columns())))
            .limit(MAX_CANDIDATES+Math.min(MAX_CANDIDATES,independent)).toList();
        if(observed!=null)observed.stream().filter(e->e.status().equals("EXISTING_PREFIX_COVERS") ||
                result.stream().anyMatch(k->k.table().equals(e.table()) && k.columns().equals(e.columns()) &&
                        k.prefixLengths().equals(e.prefixes()))).forEach(evidence::add);
        return result;
    }
    private void observe(List<IndexEvidence> out,IndexCandidate candidate,QueryFacts.Owner owner,
                         Set<String> uses,boolean covered){
        String table=owner.table();
        String ddl=metadata.definitions().get(table);
        boolean uncertain=ddl==null || !metadata.warnings().isEmpty() ||
                !covered && (ddl.contains("INVISIBLE") || metadata.indexes().get(table).stream().anyMatch(key->
                    !key.isEmpty() && (key.getFirst().name()==null || candidate.columns().getFirst().equals(key.getFirst().name()))
                    && key.stream().anyMatch(p->p.name()==null || p.prefix()!=null || !("A".equals(p.direction()) || "D".equals(p.direction())))));
        String status=uncertain?"COVERAGE_UNPROVEN":covered?"EXISTING_PREFIX_COVERS":"NEEDS_TEST";
        out.add(new IndexEvidence(table,candidate.columns(),candidate.prefixLengths(),
                new IndexCandidate.Source(owner.block(),owner.alias()),uses,status,definitionHash(ddl)));
    }
    private static String definitionHash(String ddl){
        if(ddl==null)return null;
        // Ignore only SHOW CREATE's changing table option, never a column attribute.
        String stable=ddl.replaceFirst("([)] ENGINE=[A-Za-z0-9_]+) AUTO_INCREMENT=[0-9]+(?= |$)","$1");
        try{
            byte[] bytes=stable.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    // Stable ties; an unmeasured column keeps its original slot, never a made-up score.
    private static List<String> ranked(List<String> cols,Role role,Map<String,Double> counts){
        if(counts.isEmpty() || role==Role.GROUP_OR_ORDER)return cols;
        var names=new ArrayList<>(new LinkedHashSet<>(cols));
        var sorted=names.stream().filter(counts::containsKey)
                .sorted(Comparator.comparingDouble((String c)->counts.get(c)).reversed()).toList().iterator();
        names.replaceAll(c->counts.containsKey(c)?sorted.next():c);
        return names;
    }
    private Set<String> coveredOrder(QueryFacts.Owner owner,IndexCandidate candidate){
        var sort=sortKeys.getOrDefault(owner,Set.of());
        if(sort.isEmpty())return Set.of();
        var constants=new HashSet<String>();
        for(var col:fixed)if(col.owner.equals(owner))constants.add(col.name);
        var it=sort.iterator();
        for(var col:candidate.columns()){
            if(constants.contains(col))continue;
            // If even the proposed key cannot supply this order, changing directions
            // does not justify another index with the same filtering prefix.
            if(!it.next().equals(col) || candidate.prefixLengths().containsKey(col))return Set.of();
            if(!it.hasNext())return sort;
        }
        return Set.of();
    }
    private static boolean covers(List<MetadataReader.KeyPart> key,IndexCandidate candidate,Set<String> sort){
        var cols=candidate.columns();
        if(key.size()<cols.size())return false;
        for(int i=0;i<cols.size();i++)if(!key.get(i).covers(cols.get(i),candidate.prefixLengths().get(cols.get(i))))return false;
        // A homogeneous ORDER can scan an all-A or all-D suffix in either direction.
        String direction=null;
        for(int i=0;i<cols.size();i++)if(sort.contains(cols.get(i))){
            String d=key.get(i).direction();
            if(!("A".equals(d) || "D".equals(d)) || direction!=null && !direction.equals(d))return false;
            direction=d;
        }
        return true;
    }
    private IndexCandidate fit(String table,Map<String,Role> ordered,AnalyzeOptions options){
        var columns=new ArrayList<String>();
        var reasons=new ArrayList<String>();
        var prefixes=new LinkedHashMap<String,Integer>();
        var unknown=new ArrayList<String>();
        var widths=metadata.widths().getOrDefault(table,Map.of());
        var budget=metadata.keyBudgets().getOrDefault(table,MetadataReader.KeyBudget.UNKNOWN);
        long remaining=Math.min(options.maxIndexBytes(),budget.total());
        for(var entry:ordered.entrySet()){
            String col=entry.getKey();var role=entry.getValue();
            var width=widths.getOrDefault(col,IndexWidth.UNKNOWN);
            long limit=Math.min(remaining,Math.min(options.maxIndexColumnBytes(),budget.part()));
            if(limit<=0)break;
            if(width.bytes()==0)unknown.add(col);
            else if(width.bytes()<=limit && !LOBS.contains(metadata.types().get(table).get(col)))remaining-=width.bytes();
            else{
                // SOAR leaves two bytes of headroom for shortened parts. Nonbinary prefixes count characters.
                if(width.bytesPerPrefixUnit()==0 || role==Role.GROUP_OR_ORDER)break;
                long bytes=width.bytes()<=limit?width.bytes():limit-2;
                long units=bytes/width.bytesPerPrefixUnit();
                if(units<=0)break;
                prefixes.put(col,(int)units);
                remaining-=units*width.bytesPerPrefixUnit();
            }
            columns.add(col);
            reasons.add(col+"："+switch(role){case EQUALITY->"等值条件";case RANGE->"范围条件";case GROUP_OR_ORDER->"分组或排序";});
        }
        if(columns.isEmpty())return null;
        String validation="在隔离库验证候选，比较变更前后的 EXPLAIN、实测耗时与写入开销；不保证免排序。";
        if(!budget.confirmed())validation+="行格式或页大小未确认，按保守预算预览，需复核实际引擎限制。";
        if(!unknown.isEmpty())validation+="键宽未评估："+String.join(", ",unknown)+"；不能确认整键符合预算。";
        if(!prefixes.isEmpty())validation+="前缀按列类型计字符或字节；验证前缀选择性、实际引擎限制，不能代替完整列覆盖。";
        return new IndexCandidate(table,columns,String.join("；",reasons),validation,prefixes);
    }

}
