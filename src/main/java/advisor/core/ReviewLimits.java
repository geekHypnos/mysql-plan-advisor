package advisor.core;

import java.util.Map;

/** Per-call static advisory thresholds. Zero is a real limit; values strictly above it trigger. */
public record ReviewLimits(Map<Limit,Integer> overrides) {
    public enum Limit {
        FINGERPRINT_BYTES(FingerprintLength.DEFAULT), IN_ITEMS(10), VALUES_ROWS(100), KEY_PARTS(5),
        TABLE_KEYS(10), TABLE_COLUMNS(40), LOB_COLUMNS(2), JOIN_TABLES(5),
        DISTINCT_USES(5), ROOT_AND_SUBQUERIES(5), VARCHAR_CHARACTERS(1024);
        private final int fallback;
        Limit(int fallback){this.fallback=fallback;}
        public int defaultValue(){return fallback;}
    }
    public static final ReviewLimits DEFAULT=new ReviewLimits(Map.of());
    public ReviewLimits {
        overrides=Map.copyOf(overrides);
        if(overrides.values().stream().anyMatch(n->n<0))throw new IllegalArgumentException("Review limits must be nonnegative");
    }
    public int get(Limit key){return overrides.getOrDefault(key,key.fallback);}
}
