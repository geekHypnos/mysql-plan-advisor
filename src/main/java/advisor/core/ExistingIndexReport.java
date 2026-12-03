package advisor.core;

import java.util.List;

/** Physical key overlap is evidence for manual review, not a DROP recommendation. */
public record ExistingIndexReport(String table,List<Overlap> overlaps,List<String> warnings,List<Overlap> constraintOverlaps){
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
    public ExistingIndexReport{constraintOverlaps=List.copyOf(constraintOverlaps);overlaps=List.copyOf(overlaps);warnings=List.copyOf(warnings);}
}
