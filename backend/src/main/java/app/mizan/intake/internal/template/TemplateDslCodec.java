package app.mizan.intake.internal.template;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads and writes {@link TemplateDsl} JSON strictly: unknown properties, nulls for primitives and trailing tokens
 * fail, so a stored or seeded template is exactly the closed DSL. ({@code POST /api/import-files/{id}/mapping} binds
 * the DSL with the application's mapper; the service re-encodes it with {@link #write} before storing it.) The written
 * form omits null and empty members, so it is the form the JSON Schema of docs/spec/intake.md section 6.8 describes.
 */
public final class TemplateDslCodec {

    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_EMPTY))
            .build();

    private TemplateDslCodec() {
    }

    /** @throws tools.jackson.core.JacksonException when the JSON is not a valid DSL document */
    public static TemplateDsl read(String json) {
        return STRICT.readValue(json, TemplateDsl.class);
    }

    /** @throws tools.jackson.core.JacksonException when the JSON is not a valid DSL document */
    public static TemplateDsl read(JsonNode json) {
        return STRICT.treeToValue(json, TemplateDsl.class);
    }

    /**
     * The canonical JSON form stored in {@code import_template.dsl}: defaults filled in, null and empty members
     * omitted.
     */
    public static JsonNode write(TemplateDsl dsl) {
        return STRICT.valueToTree(dsl);
    }

    /** Reads a shipped template ({@code intake/templates/*.json}, {@link TemplateManifest}). */
    public static TemplateManifest readManifest(String json) {
        return STRICT.readValue(json, TemplateManifest.class);
    }
}
