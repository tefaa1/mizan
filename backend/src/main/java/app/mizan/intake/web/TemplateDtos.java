package app.mizan.intake.web;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateSource;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.ImportFileDtos.OracleReportView;
import app.mizan.intake.web.ImportFileDtos.RowErrorView;
import app.mizan.intake.web.StatementDtos.StatementLineView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Request and response bodies of the template mapper and {@code /api/templates} (SPEC 5.4, screen 8). */
public final class TemplateDtos {

    private TemplateDtos() {
    }

    /**
     * Body of {@code POST /api/import-files/{id}/mapping}: a template for the file's layout. Creates a DRAFT (new
     * template, or the next version of {@code baseTemplateId}'s family) or updates {@code draftTemplateId}, then
     * previews it on the file. At most one of {@code draftTemplateId} and {@code baseTemplateId}.
     *
     * @param kind                statement kind the template produces
     * @param counterpartyPartyId provider or bank; null when the file or its lines name it
     * @param name                display name
     * @param draftTemplateId     the DRAFT to update
     * @param baseTemplateId      an ACTIVE or SUSPENDED version whose family gets a new DRAFT version
     * @param dsl                 the template (docs/spec/intake.md section 6)
     */
    public record TemplateMappingRequest(
            @NotNull StatementKind kind,
            UUID counterpartyPartyId,
            @NotBlank @Size(max = 120) String name,
            UUID draftTemplateId,
            UUID baseTemplateId,
            @NotNull @Valid TemplateDsl dsl) {
    }

    /** Answer of the mapping: the DRAFT (ETag = its version) and its preview on the file. */
    public record TemplateMappingResponse(ImportTemplateView template, TemplatePreviewView preview) {
    }

    /**
     * A template parsed on a file without changing the file: what activation would produce.
     *
     * @param outcome      VERIFIED, UNVERIFIED or REJECTED (the oracle's verdict)
     * @param rejectReason why it would be rejected, if it would
     * @param header       the statement-level values read
     * @param errors       the first 200 row errors
     * @param sampleLines  the first 20 lines
     * @param linesHash    SHA-256 over the sorted line hashes (two templates are equivalent when it is equal)
     * @param warnings     non-blocking findings, e.g. unbound columns
     * @param aiCorrelationId      the AI draft the template started from, if any
     * @param canonicalLinesSha256 SHA-256 over the sorted canonical lines (r3.md 4.5): equal for equivalent templates
     * @param bindings     the bound columns with their header cells
     */
    public record TemplatePreviewView(
            UUID importFileId,
            UUID templateId,
            int templateVersion,
            ImportFileState outcome,
            RejectReason rejectReason,
            OracleReportView oracle,
            StatementHeaderView header,
            int rowCount,
            int errorCount,
            List<RowErrorView> errors,
            List<StatementLineView> sampleLines,
            String linesHash,
            List<String> warnings,
            Instant previewedAt,
            UUID aiCorrelationId,
            String canonicalLinesSha256,
            List<TemplateBindingView> bindings) {
    }

    /**
     * A bound column as the file prints it (human and AI templates alike), for the mapper's header chips.
     *
     * @param headerPath  the header texts, outer first
     * @param cells       the cells that hold those texts, e.g. {@code ["G1", "G2"]} (a merged header: its first cell)
     * @param sampleCell  the first data cell of the column, null when blank
     * @param sampleValue its value as stored
     */
    public record TemplateBindingView(CanonicalField field, List<String> headerPath, List<String> cells,
            String sampleCell, String sampleValue) {
    }

    /** Statement-level values a template read from a file (amounts in minor units of {@code currency}). */
    public record StatementHeaderView(
            String statementRef,
            String statementKey,
            LocalDate periodStart,
            LocalDate periodEnd,
            LocalDate statementDate,
            String accountRef,
            UUID counterpartyPartyId,
            String currency,
            Long openingBalanceMinor,
            Long closingBalanceMinor,
            Long declaredNetMinor,
            long computedNetMinor,
            int lineCount) {
    }

    /**
     * A template version ({@code GET /api/templates}; ETag = {@code version}).
     *
     * @param id                  the version id
     * @param familyId            shared by the template's versions
     * @param fingerprint         layout fingerprint (hex SHA-256)
     * @param authorId            the author (never the spot checker)
     * @param previewOutcome      outcome of the last preview (activation needs VERIFIED, or UNVERIFIED with a passed
     *                            spot check)
     * @param spotCheckPassed     whether a SPOT_CHECK of this version was approved
     * @param version             optimistic concurrency version (If-Match of the activation)
     */
    public record ImportTemplateView(
            UUID id,
            UUID familyId,
            int templateVersion,
            String name,
            StatementKind kind,
            UUID counterpartyPartyId,
            FileFormat format,
            String fingerprint,
            TemplateState state,
            TemplateSource source,
            UUID authorId,
            UUID activatedBy,
            Instant activatedAt,
            Instant suspendedAt,
            String suspendedReason,
            UUID previewImportFileId,
            ImportFileState previewOutcome,
            OracleMethod previewOracleMethod,
            Instant previewedAt,
            boolean spotCheckPassed,
            int version,
            Instant createdAt,
            Instant updatedAt,
            TemplateDsl dsl,
            UUID aiCorrelationId) {
    }

    /** A short reference to a template version. */
    public record TemplateRefView(UUID id, UUID familyId, int templateVersion, String name, TemplateState state,
            TemplateSource source) {
    }

    /**
     * Optional body of {@code POST /api/templates/{id}/activate}.
     *
     * @param reason why a SUSPENDED version is re-activated (audited); ignored for a DRAFT
     */
    public record ActivateTemplateRequest(@Size(max = 500) String reason) {
    }
}
