package app.mizan.tax.mock;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The ETA mock's dataset ("Mock provider"): ETA-shaped raw documents keyed by uuid. Loaded at startup from every
 * classpath resource {@code seed/r2*}{@code /eta-*.json} (an array of documents or {@code {"documents": [...]}}; the
 * generator writes {@code r2a/eta-received.json}, {@code r2b/eta-received-r2b.json}, {@code r2b/eta-sent-r2b.json});
 * tests and the seed builder add documents with {@link #register}. Document shape: docs/spec/r2-tax-notes.md.
 */
@Component
public class EtaMockStore {

    private static final Logger log = LoggerFactory.getLogger(EtaMockStore.class);

    private final Map<String, JsonNode> documents = new ConcurrentHashMap<>();
    private final Map<String, Long> lastRequestNanos = new ConcurrentHashMap<>();
    private final AtomicInteger failures = new AtomicInteger();
    private volatile long minIntervalNanos;

    EtaMockStore(JsonMapper json, @Value("${app.tax.eta.mock-min-interval:0s}") Duration minInterval) {
        this.minIntervalNanos = minInterval.toNanos();
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:seed/r2*/eta-*.json");
            for (Resource resource : resources) {
                try (InputStream in = resource.getInputStream()) {
                    JsonNode file = json.readTree(in);
                    JsonNode docs = file.isArray() ? file : file.path("documents");
                    docs.forEach(this::register);
                }
            }
            if (resources.length > 0) {
                log.info("ETA mock loaded {} documents from {} files", documents.size(), resources.length);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the ETA mock dataset", e);
        }
    }

    /** Adds or replaces a document (by {@code uuid}); a later status is how the mock models a cancellation. */
    public void register(JsonNode document) {
        String uuid = document.path("uuid").asString(null);
        if (uuid == null || uuid.isBlank()) {
            throw new IllegalArgumentException("An ETA mock document needs a uuid");
        }
        documents.put(uuid, document);
    }

    public void clear() {
        documents.clear();
        lastRequestNanos.clear();
        failures.set(0);
    }

    /** The next {@code count} requests answer 429 (tests of the retry path). */
    public void failNextWithRateLimit(int count) {
        failures.set(count);
    }

    /** The mock's own rate limit per taxpayer (0 = none). */
    public void setMinInterval(Duration interval) {
        this.minIntervalNanos = interval.toNanos();
    }

    Collection<JsonNode> all() {
        return new ArrayList<>(documents.values());
    }

    JsonNode find(String uuid) {
        return documents.get(uuid);
    }

    /** True when this request must be refused with 429. */
    boolean throttle(String taxpayerId) {
        if (failures.get() > 0 && failures.getAndDecrement() > 0) {
            return true;
        }
        long interval = minIntervalNanos;
        if (interval <= 0) {
            return false;
        }
        long now = System.nanoTime();
        Long last = lastRequestNanos.put(taxpayerId, now);
        return last != null && now - last < interval;
    }

    List<String> uuids() {
        return List.copyOf(documents.keySet());
    }
}
