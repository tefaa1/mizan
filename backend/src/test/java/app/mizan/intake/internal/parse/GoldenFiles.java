package app.mizan.intake.internal.parse;

import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateManifest;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldFiles;
import app.mizan.seed.generator.WorldGenerator;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** The generator's files (docs/spec/generator.md section 2) and the shipped templates, built once per JVM. */
public final class GoldenFiles {

    /** The go-live date the generator's opening files are as of. */
    public static final LocalDate OPENING_PERIOD_END = GeneratorConfig.CUT_OVER.minusDays(1);

    private static Map<String, byte[]> files;
    private static Map<String, TemplateManifest> manifests;

    private GoldenFiles() {
    }

    public static synchronized Map<String, byte[]> files() {
        if (files == null) {
            files = WorldFiles.render(WorldGenerator.generate(GeneratorConfig.defaults()));
        }
        return files;
    }

    public static byte[] file(String name) {
        byte[] bytes = files().get(name);
        if (bytes == null) {
            throw new IllegalArgumentException("The generator renders no " + name + "; it renders " + files().keySet());
        }
        return bytes;
    }

    /** Manifests by resource file stem (swift-csv, nile-xlsx-v2, ...), in {@link TemplateManifest#R1_RESOURCES} order. */
    public static synchronized Map<String, TemplateManifest> manifests() {
        if (manifests == null) {
            Map<String, TemplateManifest> all = new LinkedHashMap<>();
            for (String resource : TemplateManifest.R1_RESOURCES) {
                try (InputStream in = GoldenFiles.class.getClassLoader().getResourceAsStream(resource)) {
                    TemplateManifest manifest = TemplateDslCodec.readManifest(
                            new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    all.put(resource.substring(resource.lastIndexOf('/') + 1, resource.length() - 5), manifest);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            manifests = all;
        }
        return manifests;
    }

    public static ParseResult.Context context(String fileName) {
        return new ParseResult.Context(fileName, "EGP", OPENING_PERIOD_END);
    }
}
