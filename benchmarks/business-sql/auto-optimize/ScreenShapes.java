package advisor.core;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;

/** Offline benchmark only: syntax admission is not authorization or an optimization. */
public final class ScreenShapes {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        var inputs = json.readTree(Files.readString(Path.of(args[0])));
        if (!inputs.isObject()) throw new IllegalArgumentException("Expected {anonymousId:sql}");
        var results = new TreeMap<String,List<String>>();
        for (var entry : inputs.properties()) {
            if (!entry.getKey().matches("[A-Z][0-9]{2,6}") || !entry.getValue().isTextual())
                throw new IllegalArgumentException("Expected anonymous ID and SQL text");
            var shapes = new ArrayList<String>();
            for (var kind : AutomaticShape.Kind.values()) {
                try {
                    AutomaticShape.parse(kind, entry.getValue().textValue());
                    shapes.add(kind.name());
                } catch (IllegalArgumentException outside) {
                    // Only the production shape guard decides eligibility.
                }
            }
            results.put(entry.getKey(), shapes);
        }
        System.out.println(json.writeValueAsString(results));
    }
}
