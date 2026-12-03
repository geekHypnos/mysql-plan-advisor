package advisor.core;

import java.util.List;

/** nextAfter, when present, is the last inspected table name, not a row offset or a total. */
public record SchemaIndexPage(String schema,List<ExistingIndexReport> tables,String nextAfter,List<String> warnings){
    public SchemaIndexPage{tables=List.copyOf(tables);warnings=List.copyOf(warnings);}
}
