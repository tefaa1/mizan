package app.mizan.seed.generator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the golden sets and the held-out locks of {@code eval/} (docs/spec/r3.md 6.1 and 8.4). A lock is written once:
 * a run that would change a frozen set fails instead of replacing it.
 *
 * <p>Usage: {@code EvalExport <evalDir>}.
 */
public final class EvalExport {

    public static final String LOCK = "heldout.lock.json";

    private EvalExport() {
    }

    public static void main(String[] args) throws IOException {
        Path eval = Path.of(args[0]);
        for (Map.Entry<String, byte[]> f : files().entrySet()) {
            Path target = eval.resolve(f.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, f.getValue());
        }
        for (Map.Entry<String, ObjectNode> l : locks().entrySet()) {
            Path target = eval.resolve(l.getKey()).resolve(LOCK);
            Files.createDirectories(target.getParent());
            if (Files.exists(target)) {
                JsonNode frozen = WorldFiles.JSON.readTree(Files.readAllBytes(target));
                if (!frozen.get("items").equals(WorldFiles.JSON.readTree(l.getValue().get("items").toString()))) {
                    throw new IllegalStateException(target + " is frozen and the generated set differs from it");
                }
                continue;
            }
            // no commit id: the freeze happened before the repository's first commit of this set
            l.getValue().put("frozenAt", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()).putNull("commit");
            Files.write(target, WorldFiles.pretty(l.getValue()));
        }
        System.out.println("written to " + eval.toAbsolutePath());
    }

    /** The golden set files, relative to {@code eval/}. */
    public static Map<String, byte[]> files() {
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (LayoutPack.Layout l : LayoutPack.layouts()) {
            out.put("template-draft/items/" + l.split() + "/" + l.id() + ".json", WorldFiles.pretty(item(l)));
        }
        out.put("match-suggest/items/dev.jsonl", jsonl(LeftoverPack.dev()));
        out.put("match-suggest/items/heldout.jsonl", jsonl(LeftoverPack.heldOut()));
        return out;
    }

    /** The locks without their freeze stamp, by set folder. */
    public static Map<String, ObjectNode> locks() {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        ObjectNode a = lock("template-draft", "LayoutPack over GeneratorConfig.heldOutDefaults()",
                GeneratorConfig.heldOutDefaults().effectiveSeed());
        for (LayoutPack.Layout l : LayoutPack.layouts()) {
            if (l.split().equals(LayoutPack.HELD_OUT)) {
                a.withArray("items").addObject().put("itemId", l.id()).put("fileSha256", WorldFiles.sha256(l.bytes()))
                        .put("itemSha256", WorldFiles.sha256(WorldFiles.pretty(item(l))));
            }
        }
        out.put("template-draft", a);
        ObjectNode b = lock("match-suggest", "LeftoverPack.heldOut()", LeftoverPack.HELD_OUT_SEED);
        for (ObjectNode n : LeftoverPack.heldOut()) {
            b.withArray("items").addObject().put("itemId", n.get("itemId").asString())
                    .put("itemSha256", WorldFiles.sha256(n.toString().getBytes(StandardCharsets.UTF_8)));
        }
        out.put("match-suggest", b);
        ObjectNode d = lock("detectors", "GeneratorConfig.detectorHeldOut() with DetectorPack",
                GeneratorConfig.detectorHeldOut().effectiveSeed());
        ArrayNode files = d.withArray("items");
        WorldFiles.render(DetectorPack.world()).forEach((name, bytes) -> files.addObject().put("itemId", name)
                .put("fileSha256", WorldFiles.sha256(bytes)));
        out.put("detectors", d);
        return out;
    }

    private static ObjectNode lock(String set, String config, long effectiveSeed) {
        ObjectNode n = WorldFiles.JSON.createObjectNode();
        n.put("set", set).put("split", LayoutPack.HELD_OUT).put("generatorConfig", config)
                .put("effectiveSeed", effectiveSeed).putArray("items");
        return n;
    }

    private static ObjectNode item(LayoutPack.Layout l) {
        ObjectNode n = WorldFiles.JSON.createObjectNode();
        n.put("itemId", l.id()).put("split", l.split());
        n.putObject("generator").put("pack", "LayoutPack").put("config",
                l.split().equals(LayoutPack.DEV) ? "defaults" : "heldOutDefaults");
        n.put("providerCode", l.providerCode()).put("fileName", l.fileName()).put("contentType", l.contentType())
                .put("bytes", l.bytes().length).put("sha256", WorldFiles.sha256(l.bytes()));
        ObjectNode t = n.putObject("truth");
        if (l.truth().unsolvable() != null) {
            t.put("unsolvable", l.truth().unsolvable());
        } else {
            t.put("canonicalLinesSha256", l.truth().canonicalLinesSha256())
                    .put("oracleMethod", l.truth().oracleMethod()).put("lineCount", l.truth().lineCount());
        }
        return n;
    }

    private static byte[] jsonl(List<ObjectNode> items) {
        List<String> lines = new ArrayList<>();
        items.forEach(i -> lines.add(i.toString()));
        return (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8);
    }
}
