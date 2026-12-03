package advisor.core;

import java.util.List;

/** An offline single-column hypothesis. Neither the table nor column is verified to exist. */
public record OfflineIndexHint(String table,String column,String status,List<Evidence> evidence,String ddlPreview,String validation){
    /** Optional named variant; just like ddlPreview it does not establish schema facts. */
    public String previewWithPrefix(String prefix){
        var columns=List.of(column);
        String name=IndexCandidate.suggestedName(prefix,columns);
        return new IndexCandidate(table,columns,"","").previewAddIndex(name);
    }
    public OfflineIndexHint{evidence=List.copyOf(evidence);}
}
