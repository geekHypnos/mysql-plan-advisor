package advisor.core;

import java.util.*;

/** Physical key overlap is evidence for manual review, not a DROP recommendation. */
public record ExistingIndexReport(String table,List<Overlap> overlaps,List<String> warnings,List<Overlap> constraintOverlaps,Status status,Map<String,List<Part>> ordinaryKeys){
    public ExistingIndexReport(String table,List<Overlap> overlaps,List<String> warnings,List<Overlap> constraints,Status status){
        this(table,overlaps,warnings,constraints,status,Map.of());
    }
    public enum Status { COMPLETE, PARTIAL, PERSISTENT_TABLE_UNCONFIRMED, INDEX_READ_FAILED }
    public ExistingIndexReport(String table,List<Overlap> overlaps,List<String> warnings,List<Overlap> constraints){
        this(table,overlaps,warnings,constraints,warnings.isEmpty()?Status.COMPLETE:Status.PARTIAL);
    }
    public enum Kind { EXACT, LEFT_PREFIX, PART_PREFIX }
    public record Part(String column,String direction,Integer prefixLength){
        public Part(String column,String direction){this(column,direction,null);}
    }
    public record Overlap(String shorter,String other,Kind kind,List<Part> shorterParts,List<Part> otherParts){
        public Overlap{shorterParts=List.copyOf(shorterParts);otherParts=List.copyOf(otherParts);}
    }
    public ExistingIndexReport(String table,List<Overlap> overlaps,List<String> warnings){
        this(table,overlaps,warnings,List.of());
    }
    /** Only strict, same-direction/same-prefix ordinary keys; never a permission to drop. */
    public List<String> coveredByProposed(IndexCandidate candidate){
        if(status!=Status.COMPLETE || !table.equals(candidate.table()))return List.of();
        var proposed=candidate.columns().stream().map(c->new Part(c,"A",candidate.prefixLengths().get(c))).toList();
        return ordinaryKeys.entrySet().stream().filter(e->!e.getValue().isEmpty() && e.getValue().size()<proposed.size()
                && proposed.subList(0,e.getValue().size()).equals(e.getValue())).map(Map.Entry::getKey).sorted().toList();
    }
    public ExistingIndexReport{
        var copied=new TreeMap<String,List<Part>>();ordinaryKeys.forEach((name,parts)->copied.put(name,List.copyOf(parts)));ordinaryKeys=Collections.unmodifiableMap(copied);
        constraintOverlaps=List.copyOf(constraintOverlaps);overlaps=List.copyOf(overlaps);warnings=List.copyOf(warnings);}
}
