package advisor.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Objects;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record Evidence(String path, Span span, String metric, Object value, String unit) {
    public record Span(int start, int end) {
        public Span {
            if (start < 0 || end < start) throw new IllegalArgumentException("Invalid UTF-16 span");
        }
    }
    public Evidence {
        if ((path == null) == (span == null) || (path != null && path.isBlank()))
            throw new IllegalArgumentException("Expected one evidence location");
        Objects.requireNonNull(metric);
        Objects.requireNonNull(unit);
        if (!(value instanceof String || value instanceof Boolean || value instanceof Long ||
              value instanceof Integer || value instanceof Double d && Double.isFinite(d)))
            throw new IllegalArgumentException("Expected a JSON scalar");
    }
    public static Evidence plan(String path,String metric,Object value,String unit) {
        return new Evidence(path,null,metric,value,unit);
    }
    public static Evidence sql(Span span,String metric,Object value,String unit) {
        return new Evidence(null,span,metric,value,unit);
    }
}
