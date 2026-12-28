package app.mizan.tax.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Box labels, order, source and last-verified date of a box map ({@code tax/boxes/<id>.json}; r2b 3.2). */
@Component
public class BoxMaps {

    /** One box of a map. */
    public record Box(String box, String labelEn, String labelAr, boolean tax) {
    }

    /** One map. */
    public record BoxMap(String id, String source, String lastVerified, Map<String, Box> boxes) {
    }

    private final JsonMapper json;
    private final Map<String, BoxMap> cache = new ConcurrentHashMap<>();

    BoxMaps(JsonMapper json) {
        this.json = json;
    }

    public BoxMap get(String id) {
        return cache.computeIfAbsent(id, this::load);
    }

    private BoxMap load(String id) {
        try (InputStream in = new ClassPathResource("tax/boxes/" + id + ".json").getInputStream()) {
            JsonNode file = json.readTree(in);
            Map<String, Box> boxes = new LinkedHashMap<>();
            for (JsonNode b : file.path("boxes")) {
                boxes.put(b.path("box").asString(), new Box(b.path("box").asString(), b.path("labelEn").asString(),
                        b.path("labelAr").asString(), b.path("tax").asBoolean()));
            }
            return new BoxMap(id, file.path("source").asString(), file.path("lastVerified").asString(), boxes);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read box map " + id, e);
        }
    }
}
