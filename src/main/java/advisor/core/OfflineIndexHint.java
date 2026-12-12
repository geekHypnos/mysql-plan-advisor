package advisor.core;

import java.util.List;

/** An offline single-column hypothesis. Neither the table nor column is verified to exist. */
public record OfflineIndexHint(String table,String column,String status,List<Evidence> evidence,String ddlPreview,String validation,List<String> fixedReferenceTargets,List<IndexCandidate.Source> sources){
    public OfflineIndexHint(String table,String column,String status,List<Evidence> evidence,String ddlPreview,String validation,List<String> fixedReferenceTargets){
        this(table,column,status,evidence,ddlPreview,validation,fixedReferenceTargets,List.of());
    }
    public OfflineIndexHint(String table,String column,String status,List<Evidence> evidence,String ddlPreview,String validation){
        this(table,column,status,evidence,ddlPreview,validation,List.of());
    }
    /** Optional named variant; just like ddlPreview it does not establish schema facts. */
    public String previewWithPrefix(String prefix){
        var columns=List.of(column);
        String name=IndexCandidate.suggestedName(prefix,columns);
        return new IndexCandidate(table,columns,"","").previewAddIndex(name);
    }
    /** Render a comparison-only spelling captured from the AST, not a DDL target to execute. */
    public String fixedReferencePreview(String target,String prefix){
        if(!fixedReferenceTargets.contains(target))throw new IllegalArgumentException("未记录此固定版目标。");
        return new IndexCandidate(target,List.of(column),"","").previewAddIndex(IndexCandidate.suggestedName(prefix,List.of(column)));
    }
    public OfflineIndexHint{evidence=List.copyOf(evidence);fixedReferenceTargets=List.copyOf(fixedReferenceTargets);sources=List.copyOf(sources);}
}
