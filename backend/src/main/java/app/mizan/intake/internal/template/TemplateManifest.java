package app.mizan.intake.internal.template;

import app.mizan.intake.StatementKind;
import java.util.List;
import java.util.Objects;

/**
 * A template shipped with the application (classpath {@code intake/templates/*.json}): the R1 layouts of SPEC 6.2 and
 * docs/spec/generator.md section 3. The seed builder installs the ones with {@code seedInstalls} through
 * {@link app.mizan.intake.IntakeApi#installActiveTemplate}; the others are references (the tour maps the Nile new
 * layout by hand, and the mapper's result must parse to the same lines as the reference).
 *
 * @param name             display name
 * @param kind             statement kind
 * @param counterpartyCode party code of the counterparty ({@code party.code}), null when the file or lines name it
 * @param sampleFile       the generator file the template is verified on
 * @param seedInstalls     whether the seed installs it ACTIVE
 * @param dsl              the template
 */
public record TemplateManifest(String name, StatementKind kind, String counterpartyCode, String sampleFile,
        boolean seedInstalls, TemplateDsl dsl) {

    /** Classpath resources of the R1 templates, in installation order. */
    public static final List<String> R1_RESOURCES = List.of(
            "intake/templates/swift-csv.json",
            "intake/templates/nile-xlsx-v1.json",
            "intake/templates/nile-xlsx-v2.json",
            "intake/templates/shiphub-xlsx.json",
            "intake/templates/pcb-xlsx.json",
            "intake/templates/dtb-mt940.json",
            "intake/templates/swift-claim-response-csv.json",
            "intake/templates/golive-opening-tb.json",
            "intake/templates/golive-pending-cod.json",
            "intake/templates/golive-remittance-in-transit.json",
            "intake/templates/golive-bank-balances.json");

    /**
     * Built-in templates of the R2 kinds, installed ACTIVE for every tenant by intake itself (r2a 2.7 CASH_COUNT_CSV,
     * r2b 11.5 STOCK_SNAPSHOT_CSV_V1 and EG_ERECEIPTS_CSV_V1); their samples ship under
     * {@code intake/templates/samples/}.
     */
    public static final List<String> BUILTIN_RESOURCES = List.of(
            "intake/templates/builtin-cash-count-csv.json",
            "intake/templates/builtin-stock-snapshot-csv.json",
            "intake/templates/builtin-eg-ereceipts-csv.json");

    public TemplateManifest {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(sampleFile, "sampleFile");
        Objects.requireNonNull(dsl, "dsl");
    }
}
