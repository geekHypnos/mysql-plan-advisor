package advisor.core;

import java.util.*;

/** Per-call policy for offline DDL findings. Names are never interpolated into SQL. */
public record DdlReviewPolicy(Set<String> allowedCharsets,Set<String> allowedCollations,
                              Set<String> allowedEngines,Set<String> discouragedColumnTypes,
                              String indexPrefix,String uniqueIndexPrefix){
    public static final DdlReviewPolicy DEFAULT=new DdlReviewPolicy(Set.of("utf8","utf8mb4"),Set.of(),
            Set.of("innodb"),Set.of("boolean"),"idx_","uk_");
    public DdlReviewPolicy {
        allowedCharsets=names(allowedCharsets);
        allowedCollations=names(allowedCollations);
        allowedEngines=names(allowedEngines);
        discouragedColumnTypes=names(discouragedColumnTypes);
        Objects.requireNonNull(indexPrefix);Objects.requireNonNull(uniqueIndexPrefix);
    }
    public DdlReviewPolicy withAllowedCollations(Set<String> collations){
        return new DdlReviewPolicy(allowedCharsets,collations,allowedEngines,discouragedColumnTypes,indexPrefix,uniqueIndexPrefix);
    }
    private static Set<String> names(Set<String> input){
        var normalized=new HashSet<String>();
        for(String item:input){
            String name=item.strip().toLowerCase(Locale.ROOT);
            if(!name.matches("[a-z_][a-z_0-9]*"))throw new IllegalArgumentException("策略清单须包含类型、字符集、排序规则或引擎名称。");
            normalized.add(name);
        }
        return Set.copyOf(normalized);
    }
}
