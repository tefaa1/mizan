package app.mizan.seed.generator;

import java.nio.file.Path;
import java.util.Map;

/**
 * Writes every generated file (statements, bank files, go-live files, claim response, webhooks.jsonl,
 * backfill-orders.jsonl, labels.json, manifest.json) into a folder.
 *
 * <p>Usage: {@code GeneratorMain [outputDir] [--held-out] [--seed=N]}; the default folder is
 * {@code target/generated}.
 */
public final class GeneratorMain {

    private GeneratorMain() {
    }

    public static void main(String[] args) {
        Path out = Path.of("target", "generated");
        GeneratorConfig cfg = GeneratorConfig.defaults();
        for (String a : args) {
            if (a.equals("--held-out")) {
                cfg = cfg.withHeldOut(true);
            } else if (a.startsWith("--seed=")) {
                long seed = Long.parseLong(a.substring("--seed=".length()));
                cfg = new GeneratorConfig(seed, cfg.heldOut(), cfg.novemberOrders(), cfg.historyOrdersByMonth(),
                        cfg.novemberProviderShare());
            } else {
                out = Path.of(a);
            }
        }
        GeneratedWorld world = WorldGenerator.generate(cfg);
        Map<String, byte[]> files = WorldFiles.render(world);
        WorldFiles.write(files, out);
        System.out.printf("seed %d heldOut %s: %d orders, %d shipments, %d webhook events, %d planted cases%n",
                cfg.seed(), cfg.heldOut(), world.orders().size(), world.shipments().size(), world.webhooks().size(),
                world.planted().size());
        files.forEach((name, bytes) -> System.out.printf("  %-52s %9d bytes  %s%n", name, bytes.length,
                WorldFiles.sha256(bytes).substring(0, 16)));
        System.out.println("written to " + out.toAbsolutePath());
    }
}
