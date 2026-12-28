package app.mizan.platform.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import app.mizan.platform.tenancy.PlatformDataTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.core.util.Separators;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API contract (SPEC 2.6): the OpenAPI document of the application as it runs (no test-only endpoints), written to
 * {@code web/src/api/openapi.json} for {@code npm run gen:api}. Keys are sorted and lines end with LF, so the file only
 * changes when the API does (CI fails when the build changes the committed file).
 *
 * <p>Runs with the mock AI mode: with the switch off the AI routes do not exist, and the contract would lack them.
 *
 * <p>The target is {@code ../web/src/api/openapi.json} from the backend directory, or the system property
 * {@code mizan.openapi.output}. When the target's directory does not exist (a lane copy of the backend without the web
 * app), only {@code target/openapi.json} is written.
 */
@PlatformDataTest
@TestPropertySource(properties = {"app.ai.mode=mock", "app.ai.mock.latency-ms.max=0"})
class OpenApiContractIT {

    private static final Logger log = LoggerFactory.getLogger(OpenApiContractIT.class);

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Test
    void writesTheContractForTheWebApp() throws Exception {
        MvcResult result = mvc.perform(get("/api/openapi")).andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode document = json.readTree(result.getResponse().getContentAsByteArray());

        assertThat(document.path("openapi").asString()).startsWith("3.");
        assertThat(paths(document)).contains(
                "/api/approval-requests", "/api/approval-requests/{id}", "/api/approval-requests/{id}/decisions",
                "/api/documents/{id}/content", "/api/demo/files", "/api/demo/files/{name}", "/api/outbox",
                "/api/webhooks/{connectorId}", "/api/webhook-inbox", "/api/webhook-inbox/{id}/replay", "/api/users",
                "/api/role-grants", "/api/role-grants/{id}/revoke", "/api/entities/current",
                "/api/entities/{id}/settings", "/api/parties", "/api/ai/settings", "/api/ai/calls");
        assertThat(paths(document)).noneMatch(path -> path.startsWith("/api/test/") || path.startsWith("/mock/"));

        String text = pretty(document);
        Path target = Path.of(System.getProperty("mizan.openapi.output", "../web/src/api/openapi.json"));
        write(Path.of("target", "openapi.json"), text);
        if (Files.isDirectory(target.toAbsolutePath().getParent())) {
            write(target, text);
            log.info("Wrote the OpenAPI contract to {}", target.toAbsolutePath().normalize());
        } else {
            log.info("{} does not exist; wrote the OpenAPI contract to target/openapi.json only",
                    target.toAbsolutePath().getParent().normalize());
        }
    }

    private static List<String> paths(JsonNode document) {
        List<String> paths = new ArrayList<>();
        document.path("paths").propertyNames().forEach(paths::add);
        return paths;
    }

    /**
     * Two-space indentation, {@code "key": value}, LF line ends, keys sorted at every level, the root's tags sorted by
     * name (springdoc lists them in bean discovery order), final newline.
     */
    @SuppressWarnings("unchecked")
    private String pretty(JsonNode document) {
        Map<String, Object> root = (Map<String, Object>) sorted(document);
        if (root.get("tags") instanceof List<?> tags) {
            List<Object> byName = new ArrayList<>(tags);
            byName.sort(Comparator.comparing((Object tag) -> tag instanceof Map<?, ?> map
                    && map.get("name") instanceof JsonNode name ? name.asString() : String.valueOf(tag)));
            root.put("tags", byName);
        }
        DefaultIndenter indenter = new DefaultIndenter("  ", "\n");
        DefaultPrettyPrinter printer = new DefaultPrettyPrinter(Separators.createDefaultInstance()
                .withObjectNameValueSpacing(Separators.Spacing.AFTER))
                .withObjectIndenter(indenter)
                .withArrayIndenter(indenter);
        return json.writer().with(printer).writeValueAsString(root) + "\n";
    }

    private static Object sorted(JsonNode node) {
        if (node.isObject()) {
            Map<String, Object> map = new TreeMap<>();
            node.properties().forEach(entry -> map.put(entry.getKey(), sorted(entry.getValue())));
            return map;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>();
            node.values().forEach(value -> list.add(sorted(value)));
            return list;
        }
        return node;
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }
}
