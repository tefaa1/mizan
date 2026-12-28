package app.mizan.intake.internal.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.web.DomainException;
import app.mizan.seed.generator.DecemberBank;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.LayoutPack;
import app.mizan.seed.generator.StatementWriters;
import app.mizan.seed.generator.WorldFiles;
import app.mizan.seed.generator.WorldGenerator;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The hosted demo's allowlist is what the generator makes; {@code -Dauthor.fixtures=true} rewrites it. */
class SyntheticFilesTest {

    static Map<String, byte[]> samples() {
        GeneratedWorld world = WorldGenerator.generate(GeneratorConfig.defaults());
        Map<String, byte[]> files = new TreeMap<>(WorldFiles.render(world));
        files.keySet().removeIf(name -> name.endsWith(".json") || name.endsWith(".jsonl"));
        files.put(DecemberBank.FILE, StatementWriters.render(DecemberBank.statement(world)));
        LayoutPack.layouts().stream().filter(l -> l.split().equals(LayoutPack.DEV))
                .forEach(l -> files.put(l.fileName(), l.bytes()));
        return files;
    }

    @Test
    void theBundledListIsTheGeneratedOne() throws Exception {
        String expected = samples().entrySet().stream().map(e -> SyntheticFiles.sha256(e.getValue()) + "  "
                + e.getKey()).collect(Collectors.joining("\n")) + "\n";
        Path file = Path.of("src/main/resources/" + SyntheticFiles.LIST);
        if (Boolean.getBoolean("author.fixtures")) {
            Files.writeString(file, expected);
        }
        assertThat(Files.readString(file).replace("\r\n", "\n")).isEqualTo(expected);
    }

    @Test
    void onlyTheHostedDemoRefusesOtherFiles() {
        byte[] other = "a,b\n".getBytes(StandardCharsets.UTF_8);
        assertThatCode(() -> new SyntheticFiles(false).check(other)).doesNotThrowAnyException();
        SyntheticFiles hosted = new SyntheticFiles(true);
        assertThatThrownBy(() -> hosted.check(other)).isInstanceOf(DomainException.class);
        assertThatCode(() -> hosted.check(samples().get("nile-statement-2026-11-26.xlsx"))).doesNotThrowAnyException();
    }
}
