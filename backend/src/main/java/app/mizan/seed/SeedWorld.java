package app.mizan.seed;

import app.mizan.commerce.BackfillRecord;
import app.mizan.seed.generator.DecemberBank;
import app.mizan.seed.generator.DetectorPack;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.StatementWriters;
import app.mizan.seed.generator.WorldFiles;
import app.mizan.seed.generator.WorldGenerator;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The generator's R1 world (docs/spec/generator.md, {@link GeneratorConfig#defaults()}) and its rendered files, built
 * once on first use. The seed builder feeds it to the real services; {@link SeedStoreOrderSource} pages its backfill.
 */
@Component
public class SeedWorld {

    /** {@code app.seed.world} of the detector evaluation (r3.md 8.4); any other value is the demo world. */
    static final String DETECTOR_HELD_OUT = "detector-held-out";

    private final JsonMapper json;
    private final String name;
    private volatile Loaded loaded;

    SeedWorld(JsonMapper json, @Value("${app.seed.world:demo}") String name) {
        this.json = json;
        this.name = name;
    }

    private record Loaded(GeneratedWorld world, Map<String, byte[]> files, JsonNode manifest, JsonNode labels,
            List<BackfillRecord> backfill) {
    }

    private Loaded loaded() {
        Loaded current = loaded;
        if (current == null) {
            synchronized (this) {
                current = loaded;
                if (current == null) {
                    GeneratedWorld world = DETECTOR_HELD_OUT.equals(name) ? DetectorPack.world()
                            : WorldGenerator.generate(GeneratorConfig.defaults());
                    Map<String, byte[]> files = WorldFiles.render(world);
                    // R3 tour sample (r3.md 5.8): beside the R1 world, whose manifest and labels stay as they were
                    files.put(DecemberBank.FILE, StatementWriters.render(DecemberBank.statement(world)));
                    List<BackfillRecord> backfill = new ArrayList<>();
                    for (String line : new String(files.get(WorldFiles.BACKFILL), StandardCharsets.UTF_8).split("\n")) {
                        if (line.isBlank()) {
                            continue;
                        }
                        JsonNode record = json.readTree(line);
                        JsonNode shipment = record.get("shipment");
                        backfill.add(new BackfillRecord(record.get("order"),
                                shipment == null || shipment.isNull() ? null : shipment));
                    }
                    current = new Loaded(world, files, json.readTree(files.get(WorldFiles.MANIFEST)),
                            json.readTree(files.get(WorldFiles.LABELS)), List.copyOf(backfill));
                    loaded = current;
                }
            }
        }
        return current;
    }

    /** The generated world. */
    public GeneratedWorld world() {
        return loaded().world();
    }

    /** The bytes of a rendered file by name ({@code manifest.json} lists them). */
    public byte[] file(String name) {
        byte[] bytes = loaded().files().get(name);
        if (bytes == null) {
            throw new NoSuchElementException("The generator renders no file " + name);
        }
        return bytes;
    }

    /** {@code manifest.json}. */
    public JsonNode manifest() {
        return loaded().manifest();
    }

    /** {@code labels.json}: the ground truth of every planted case. */
    public JsonNode labels() {
        return loaded().labels();
    }

    /** {@code backfill-orders.jsonl} as records. */
    public List<BackfillRecord> backfill() {
        return loaded().backfill();
    }

    /** The generator seed of the world. */
    public long generatorSeed() {
        return world().config().seed();
    }
}
