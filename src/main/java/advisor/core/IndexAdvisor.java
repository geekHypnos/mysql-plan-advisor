package advisor.core;

import java.util.*;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.schema.Column;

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
    private final Map<QueryFacts.Owner,EnumMap<Role,List<String>>> buckets=new LinkedHashMap<>();
    private final Set<Bound> fixed=new HashSet<>();
    private final Map<QueryFacts.Owner,Set<String>> sortKeys=new HashMap<>();
    private final MetadataReader metadata;

    private IndexAdvisor(QueryFacts facts,MetadataReader metadata){
        this.metadata=metadata;
        for(var r:facts.refs()){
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
        return prepare(facts,metadata).candidates(options,Map.of(),0);
    }
    static IndexAdvisor prepare(QueryFacts facts,MetadataReader metadata){
        var advisor=new IndexAdvisor(facts,metadata);
        for(var k:facts.usingKeys()){
            var l=advisor.resolve(k.left());var r=advisor.resolve(k.right());
            if(l==null || r==null)continue;
            if(k.lookupSide()==null || k.lookupSide().contains(l.owner))advisor.peer(l,r,Role.EQUALITY);
            if(k.lookupSide()==null || k.lookupSide().contains(r.owner))advisor.peer(r,l,Role.EQUALITY);
        }
        var ignored=new HashSet<Integer>();
        for(var p:facts.predicates()){
            boolean usable=p.conjunctive() && advisor.predicate(p);
            if(!usable && p.origin()==QueryFacts.Origin.WHERE)ignored.add(p.block());
        }
        for(var key:facts.indexSuffixes(facts.bindings(),r->advisor.eligible(advisor.bound.get(r.node()),Role.GROUP_OR_ORDER))){
            var col=advisor.bound.get(key.column());
            if(ignored.contains(col.owner.block()))continue;
            advisor.add(col,Role.GROUP_OR_ORDER);
            if(key.clause()==QueryFacts.Clause.ORDER && !advisor.fixed.contains(col))
                advisor.sortKeys.computeIfAbsent(col.owner,k->new LinkedHashSet<>()).add(col.name);
        }
        return advisor;
    }
    Map<String,Set<String>> filterColumns(){
        var needed=new TreeMap<String,Set<String>>();
        buckets.forEach((owner,parts)->parts.forEach((role,cols)->{
            if(role!=Role.GROUP_OR_ORDER)needed.computeIfAbsent(owner.table(),k->new TreeSet<>()).addAll(cols);
        }));
        return needed;
    }
    private boolean predicate(QueryFacts.Predicate p){
        var e=p.expression();var lookup=p.lookupSide();boolean usable=false;
        var pair=IndexPredicate.membership(p);
        if(pair!=null){
            var outer=bound.get(pair.outer());var inner=bound.get(pair.inner());
            if(outer!=null && inner!=null && outer.owner.block()!=inner.owner.block()){
                usable|=peer(outer,inner,Role.EQUALITY);
                usable|=peer(inner,outer,Role.EQUALITY);
            }
        }
        for(var part:IndexPredicate.parts(e)){
            var col=bound.get(part.column());if(col==null || lookup!=null && !lookup.contains(col.owner))continue;
            var role=part.equality()?Role.EQUALITY:Role.RANGE;
            if(e instanceof IsNullExpression){
                if(col.nullable){
                    usable|=add(col,role);
                    if(role==Role.EQUALITY && p.origin()==QueryFacts.Origin.WHERE)fixed.add(col);
                }
                continue;
            }
            if(IndexWidth.packedLabel(col.type) && !(e instanceof InExpression) && role==Role.RANGE)continue;
            if(e instanceof LikeExpression && !stringType(col.type))continue;
            if(part.peer()!=null){
                usable|=peer(col,bound.get(part.peer()),role);
            }else if(part.values().stream().allMatch(v->literal(col,v))){
                usable|=add(col,role);
                if(role==Role.EQUALITY && p.origin()==QueryFacts.Origin.WHERE && part.values().size()==1 &&
                        part.values().getFirst() instanceof Expression v &&
                        SqlRules.fixesKey(new MetadataReader.BoundColumn(col.name,col.type,col.text),v))fixed.add(col);
            }
        }
        return usable;
    }
    private boolean peer(Bound col,Bound right,Role role){
        if(right==null || col.owner.equals(right.owner) || col.text.conflicts(right.text))return false;
        if((IndexWidth.packed(col.type) || IndexWidth.packed(right.type)) &&
                !(col.owner.table().equals(right.owner.table()) && col.name.equals(right.name)))return false;
        return !(stringType(col.type) && NUMERIC.contains(right.type)) && add(col,role);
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
    private boolean add(Bound col,Role role){
        if(!eligible(col,role))return false;
        buckets.computeIfAbsent(col.owner,k->new EnumMap<>(Role.class)).computeIfAbsent(role,k->new ArrayList<>()).add(col.name);
        return true;
    }
    List<IndexCandidate> candidates(AnalyzeOptions options,Map<String,Map<String,Double>> scores,double minPercent){
        if(options.maxIndexColumns()==0)return List.of();
        var out=new ArrayList<IndexCandidate>();
        buckets.forEach((owner,parts)->{
            var ordered=new LinkedHashMap<String,Role>();
            parts.forEach((role,cols)->{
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
            var ordering=coveredOrder(owner,candidate);
            if(metadata.indexes().get(owner.table()).stream().anyMatch(k->covers(k,candidate,ordering)))return;
            if(out.stream().noneMatch(c->c.table().equals(candidate.table()) && c.columns().equals(candidate.columns()) &&
                    c.prefixLengths().equals(candidate.prefixLengths())))out.add(candidate);
        });
        return out.stream().sorted(Comparator.comparing(IndexCandidate::table).thenComparing(c->String.join(",",c.columns())))
            .limit(MAX_CANDIDATES).toList();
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
        long remaining=options.maxIndexBytes();
        for(var entry:ordered.entrySet()){
            String col=entry.getKey();var role=entry.getValue();
            var width=widths.getOrDefault(col,IndexWidth.UNKNOWN);
            long limit=Math.min(remaining,options.maxIndexColumnBytes());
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
        if(!unknown.isEmpty())validation+="键宽未评估："+String.join(", ",unknown)+"；不能确认整键符合预算。";
        if(!prefixes.isEmpty())validation+="前缀按列类型计字符或字节；验证前缀选择性、实际引擎限制，不能代替完整列覆盖。";
        return new IndexCandidate(table,columns,String.join("；",reasons),validation,prefixes);
    }

}
