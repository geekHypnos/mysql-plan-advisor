package advisor.internal;

import advisor.core.IndexCandidate;
import java.util.*;

/** Request-local, before redaction. Never serialize this object into a report. */
public record IndexEvidence(String table,List<String> columns,Map<String,Integer> prefixes,
                            IndexCandidate.Source source,Set<String> uses,String status,String definition) {
    public IndexEvidence {
        columns=List.copyOf(columns);
        prefixes=Map.copyOf(prefixes);
        uses=Set.copyOf(uses);
    }
}
