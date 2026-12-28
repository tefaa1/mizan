package app.mizan.intake;

import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Intake's Java entry points for the seed builder (SPEC 6.2: "built through the real services") and for tests. Each
 * method runs the same code path as its HTTP endpoint, inside the caller's transaction, for the tenant bound in
 * {@code TenantContext}; the acting user is the signed-in user, or the tenant's system user when there is none.
 *
 * <p>Business modules do not call this interface (docs/spec/lanes.md: no module injects another business module's
 * bean): they read {@code intake.v_*} and exchange the jobs of {@link IntakeJobs}.
 */
public interface IntakeApi {

    /**
     * Uploads a file like {@code POST /api/import-files}: size check (25 MB), SHA-256 dedupe (a byte-identical file of
     * the entity that is not REJECTED is returned with {@code duplicate = true}), document storage, audit, and the
     * {@code intake.process-file} job. Processing happens when the job runs (the seed builder drains the queue).
     *
     * @throws app.mizan.platform.web.DomainException 413 {@code file_too_large}, 400 {@code empty_file},
     *                                                422 {@code kind_not_supported}
     */
    UploadOutcome upload(FileUpload upload);

    /**
     * Installs a template version as ACTIVE (source SEED): validates the DSL, fingerprints {@code sample}, parses it
     * and runs the oracle; refuses the install unless the sample is VERIFIED. Audited as {@code intake.template.installed}.
     *
     * @throws app.mizan.platform.web.DomainException 422 {@code invalid_template} (DSL or sample problems),
     *                                                409 {@code fingerprint_in_use} (another ACTIVE template has the layout)
     */
    InstalledTemplate installActiveTemplate(TemplateInstall install);

    /**
     * A file to upload.
     *
     * @param entityId        legal entity the file is for (must be in scope)
     * @param fileName        name as received (the path is stripped)
     * @param contentType     declared content type (the scan sniffs the real one)
     * @param content         the bytes (not copied; do not change them afterwards)
     * @param kindHint        the statement kind, if the uploader knows it; a found template must agree
     * @param counterpartyHint the counterparty party, if the uploader knows it; a found template must agree
     */
    record FileUpload(UUID entityId, String fileName, String contentType, byte[] content, StatementKind kindHint,
            UUID counterpartyHint) {

        public FileUpload {
            Objects.requireNonNull(entityId, "entityId");
            Objects.requireNonNull(fileName, "fileName");
            Objects.requireNonNull(contentType, "contentType");
            Objects.requireNonNull(content, "content");
        }
    }

    /**
     * What an upload did.
     *
     * @param importFileId the new file, or the existing one for a duplicate
     * @param state        its state now (UPLOADED for a new file)
     * @param duplicate    true when the bytes were already imported (HTTP 200 with {@code duplicateOf})
     */
    record UploadOutcome(UUID importFileId, ImportFileState state, boolean duplicate) {

        public UploadOutcome {
            Objects.requireNonNull(importFileId, "importFileId");
            Objects.requireNonNull(state, "state");
        }
    }

    /**
     * A template to install as ACTIVE.
     *
     * @param name                display name, e.g. {@code Swift CSV}
     * @param kind                statement kind it produces (must be supported in R1)
     * @param counterpartyPartyId provider or bank party, null for layouts that name it per file or line
     * @param dsl                 the template DSL document (docs/spec/intake.md section 6)
     * @param sampleFileName      name of the sample file (FILE_NAME value sources read it)
     * @param sample              bytes of a file in this layout; fingerprinted and verified before activation
     */
    record TemplateInstall(String name, StatementKind kind, UUID counterpartyPartyId, JsonNode dsl,
            String sampleFileName, byte[] sample) {

        public TemplateInstall {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(dsl, "dsl");
            Objects.requireNonNull(sampleFileName, "sampleFileName");
            Objects.requireNonNull(sample, "sample");
        }
    }

    /**
     * An installed template version.
     *
     * @param templateId      the version id
     * @param familyId        the template's family (equal to templateId for version 1)
     * @param templateVersion its version number
     * @param fingerprint     the layout fingerprint (hex SHA-256)
     * @param oracleMethod    the oracle tier that verified the sample
     */
    record InstalledTemplate(UUID templateId, UUID familyId, int templateVersion, String fingerprint,
            OracleMethod oracleMethod) {
    }
}
