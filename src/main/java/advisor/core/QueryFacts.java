package advisor.core;

import java.util.*;
import net.sf.jsqlparser.schema.Column;

record QueryFacts(List<Ref> refs,Map<Column,Ref> derivedPeers,List<Ref> derivedGroups,List<Predicate> predicates,List<Page> pages,List<Suffix> suffixes,List<OuterEdge> outerEdges,List<UsingKey> usingKeys,List<AnalysisReport.IndexSuffixOmission> shapeOmissions,int blockCount,Set<Integer> rootBlocks) {
    IdentityHashMap<Column,Ref> bindings(){
        var bindings=new IdentityHashMap<Column,Ref>();
        for(var ref:refs)bindings.put(ref.node(),ref);
        return bindings;
    }
    // A partial/cross-owner list is not an independent grouping or ordering recipe.
    List<Suffix> indexSuffixes(Map<Column,Ref> bindings,java.util.function.Predicate<Ref> eligible){
        return indexSuffixes(bindings,eligible,o->{});
    }
    List<Suffix> indexSuffixes(Map<Column,Ref> bindings,java.util.function.Predicate<Ref> eligible,
                               java.util.function.Consumer<AnalysisReport.IndexSuffixOmission> omitted){
        shapeOmissions.forEach(omitted);
        var owners=new HashMap<Integer,Owner>();var rejected=new HashSet<Integer>();
        var keys=new ArrayList<Suffix>();
        for(var key:suffixes){
            if(!key.indexShape())continue;
            var ref=Objects.requireNonNull(bindings.get(key.column()));
            var owner=ref.owner();
            String reason=owner==null || ref.block()!=owner.block()?"COLUMN_NOT_LOCALLY_BOUND":
                    !eligible.test(ref)?"COLUMN_NOT_INDEXABLE":
                    !owner.equals(owners.computeIfAbsent(ref.block(),b->owner))?"MULTIPLE_TABLE_INSTANCES":null;
            if(reason!=null){
                rejected.add(ref.block());omitted.accept(new AnalysisReport.IndexSuffixOmission(ref.block(),key.clause().name(),reason));
            }
            keys.add(key);
        }
        keys.removeIf(k->rejected.contains(bindings.get(k.column()).block()));
        return keys;
    }
    record OuterEdge(net.sf.jsqlparser.statement.select.Join join,QueryScope.Output nullable,net.sf.jsqlparser.expression.Expression where){}
    enum Origin { WHERE, JOIN_ON }
    enum Clause { GROUP, ORDER }
    record Predicate(int block,net.sf.jsqlparser.expression.Expression expression,boolean conjunctive,int joinId,QueryScope.Output lookupSide){
        Origin origin(){return joinId==0?Origin.WHERE:Origin.JOIN_ON;}
    }
    // Two operand bindings share one source token; never bind a merged WHERE ref to either.
    record UsingKey(Ref left,Ref right,int joinId,QueryScope.Output lookupSide){}
    record Suffix(Column column,Clause clause,boolean indexShape,Column proofColumn){
        Suffix(Column column,Clause clause,boolean indexShape){this(column,clause,indexShape,column);}
    }
    record Page(int block,net.sf.jsqlparser.expression.LongValue offset){}
    enum Status { SOURCE_ONLY, BOUND, UNKNOWN, AMBIGUOUS, MERGED, PROJECTION }
    record Owner(int block,String alias,String table){}
    record Ref(int block,Column node,Status status,Owner owner){}
}
