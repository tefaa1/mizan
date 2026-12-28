package app.mizan.ai.config;

import app.mizan.ai.AiMode;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.platform.ai.AiProperties;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The mode resolved once at startup (r3.md 3.2); an impossible combination fails the startup with one line. */
@Component
@ConditionalOnAiEnabled
public class AiRuntime {

    private static final Logger log = LoggerFactory.getLogger(AiRuntime.class);

    private final AiMode mode;
    private final String model;

    @Autowired
    AiRuntime(AiProperties platform, AiModuleProperties properties,
            @Value("${app.demo.hosted:false}") boolean hosted) {
        this(platform, properties, hosted, platform.mode() == app.mizan.platform.ai.AiMode.MOCK
                ? Optional.empty() : credentialSource());
    }

    AiRuntime(AiProperties platform, AiModuleProperties properties, boolean hosted, Optional<String> credentials) {
        this.mode = resolve(platform.mode(), properties.record(), hosted, credentials);
        this.model = platform.model() == null || platform.model().isBlank() ? "claude-opus-5-5" : platform.model();
        if (mode == AiMode.LIVE) {
            if (!properties.prices().containsKey(model)) {
                throw new IllegalStateException("app.ai.model=" + model + " has no price under app.ai.prices, so the "
                        + "budgets could not limit its cost. Add its price or use another model.");
            }
            log.info("AI mode: live (model {}, credential source: {})", model, credentials.orElseThrow());
        } else {
            log.info("AI mode: mock (fixtures, no network)");
        }
    }

    static AiMode resolve(app.mizan.platform.ai.AiMode configured, boolean record, boolean hosted,
            Optional<String> credentials) {
        if (hosted && configured != app.mizan.platform.ai.AiMode.MOCK) {
            throw new IllegalStateException("app.demo.hosted=true allows only app.ai.mode=mock or off, not "
                    + configured.setting() + ".");
        }
        AiMode resolved = switch (configured) {
            case MOCK -> AiMode.MOCK;
            case AUTO -> credentials.isPresent() ? AiMode.LIVE : AiMode.MOCK;
            case LIVE -> {
                if (credentials.isEmpty()) {
                    throw new IllegalStateException("app.ai.mode=live, but no Anthropic credential was found "
                            + "(environment or an ant auth login profile). Use APP_AI_MODE=mock or off.");
                }
                yield AiMode.LIVE;
            }
            case OFF -> throw new IllegalStateException("app.ai.mode=off defines no AI bean.");
        };
        if (record && resolved != AiMode.LIVE) {
            throw new IllegalStateException("app.ai.record=true needs the live mode; the resolved mode is mock.");
        }
        return resolved;
    }

    public AiMode mode() {
        return mode;
    }

    /** The configured model id, e.g. {@code claude-opus-5-5}. */
    public String model() {
        return model;
    }

    /** {@code env} or {@code profile}: the kind of credential the SDK's chain would find; never its value. */
    static Optional<String> credentialSource() {
        if (present(System.getenv("ANTHROPIC_API_KEY")) || present(System.getenv("ANTHROPIC_AUTH_TOKEN"))) {
            return Optional.of("env");
        }
        for (Path dir : configDirs()) {
            Path credentials = dir.resolve("credentials");
            if (!Files.isDirectory(credentials)) {
                continue;
            }
            try (DirectoryStream<Path> files = Files.newDirectoryStream(credentials, "*.json")) {
                if (files.iterator().hasNext()) {
                    return Optional.of("profile");
                }
            } catch (java.io.IOException e) {
                log.debug("AI credential directory is not readable");
            }
        }
        return Optional.empty();
    }

    private static java.util.List<Path> configDirs() {
        java.util.List<Path> dirs = new java.util.ArrayList<>();
        String explicit = System.getenv("ANTHROPIC_CONFIG_DIR");
        if (present(explicit)) {
            return java.util.List.of(Path.of(explicit));
        }
        String home = System.getProperty("user.home");
        if (present(home)) {
            dirs.add(Path.of(home, ".config", "anthropic"));
        }
        String appData = System.getenv("APPDATA");
        if (present(appData)) {
            dirs.add(Path.of(appData, "Anthropic"));
        }
        return dirs;
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
