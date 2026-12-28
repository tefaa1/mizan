package app.mizan.intake.web;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.web.StatementDtos.StatementLineView;
import app.mizan.intake.web.TemplateDtos.TemplatePreviewView;
import app.mizan.intake.web.TemplateDtos.TemplateRefView;
import app.mizan.platform.approvals.ApprovalState;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies of {@code /api/import-files} (SPEC 5.4, screens 7 and 8). */
public final class ImportFileDtos {

    private ImportFileDtos() {
    }

    /**
     * A file of the import center.
     *
     * @param sha256Hex       hex SHA-256 of the bytes (the dedupe key)
     * @param format          sniffed format, null before SCANNED
     * @param kind            statement kind (the upload hint until a template is found)
     * @param rejectReason    why the file is REJECTED, null otherwise
     * @param templateId      template version that parsed the file
     * @param oracleMethod    oracle tier that verified it
     * @param rowCount        data rows parsed into lines
     * @param errorCount      rows that failed to parse
     * @param statementId     the statement revision parsed from the file (also while PENDING), if any
     * @param documentId      the stored bytes ({@code GET /api/documents/{id}} when the platform serves it)
     */
    public record ImportFileView(
            UUID id,
            UUID entityId,
            String fileName,
            String sha256Hex,
            long sizeBytes,
            FileFormat format,
            StatementKind kind,
            UUID counterpartyPartyId,
            ImportFileState state,
            RejectReason rejectReason,
            UUID templateId,
            Integer templateVersion,
            OracleMethod oracleMethod,
            Integer rowCount,
            int errorCount,
            UUID statementId,
            UUID documentId,
            UUID uploadedBy,
            Instant uploadedAt,
            Instant stateChangedAt) {
    }

    /**
     * Answer of {@code POST /api/import-files}: 201 with the new file, or 200 with the existing file and
     * {@code duplicateOf} = its id when the same bytes were already imported for the entity.
     */
    public record ImportFileUploadResponse(ImportFileView file, UUID duplicateOf) {
    }

    /**
     * One file with everything the import center and the mapper show.
     *
     * @param oracle      the oracle report, null before PARSED
     * @param errors      the first 200 row errors
     * @param template    the template version that parsed it, if any
     * @param drafts      DRAFT templates whose last preview ran on this file (the mapper offers to continue them)
     * @param spotCheck   the file's spot check, if one was requested
     * @param lastPreview the last mapper preview on this file, if any
     * @param aiDraft     the last AI draft of the file, null when none was asked
     */
    public record ImportFileDetail(
            ImportFileView file,
            OracleReportView oracle,
            List<RowErrorView> errors,
            TemplateRefView template,
            List<TemplateRefView> drafts,
            SpotCheckView spotCheck,
            TemplatePreviewView lastPreview,
            AiDraftView aiDraft) {
    }

    /**
     * The last AI draft asked for a file (R3 feature A).
     *
     * @param correlationId its calls and trace ({@code GET /api/ai/calls?correlationId=})
     * @param state         QUEUED, RUNNING, DRAFTED or FAILED
     * @param failure       reason key of a FAILED draft, else null
     * @param attempts      drafts asked for this file (at most 3)
     * @param provenance    LIVE, RECORDED, AUTHORED or BASELINE; null before an answer
     */
    public record AiDraftView(UUID correlationId, String state, String failure, int attempts, String provenance) {
    }

    /**
     * A row that could not be parsed.
     *
     * @param row     row in the source file (1-based); 0 for a statement value not read from a cell (file name, entity)
     * @param column  column letter, if the problem is one cell
     * @param field   the canonical field being read, if any
     * @param code    stable code (docs/spec/intake.md section 6.4), e.g. {@code unparseable_amount}
     * @param message what was wrong, with the offending text
     */
    public record RowErrorView(int row, String column, CanonicalField field, String code, String message) {
    }

    /**
     * The oracle's verdict on a parse (docs/spec/intake.md section 5).
     *
     * @param outcome             VERIFIED, UNVERIFIED or REJECTED
     * @param method              the tier that decided; null when REJECTED
     * @param badge               one line for the UI, e.g. "Summary totals match"
     * @param tiers               every tier, in order, with whether it applied and passed
     * @param totals              declared vs computed totals (tier 1)
     * @param identityRowsChecked rows the per-row identity checked (tier 3)
     * @param identityRowsFailed  rows where it failed
     * @param identityFailedRows  source rows of the first 50 failures
     * @param bankStatementLineId the bank credit that confirmed the net (tier 2), if any
     */
    public record OracleReportView(
            ImportFileState outcome,
            OracleMethod method,
            String badge,
            List<OracleTierView> tiers,
            List<TotalCheckView> totals,
            Integer identityRowsChecked,
            Integer identityRowsFailed,
            List<Integer> identityFailedRows,
            UUID bankStatementLineId) {
    }

    /** One oracle tier: whether it applied to the file and whether it passed. */
    public record OracleTierView(OracleMethod method, boolean applicable, boolean passed, String detail) {
    }

    /** A declared total next to the computed one (amounts in minor units, LINE_COUNT as a count). */
    public record TotalCheckView(DeclaredTotal total, Long declared, long computed, boolean matches) {
    }

    /**
     * The first rows of a file as raw cells, for the mapper's grid ({@code GET /api/import-files/{id}/grid}).
     *
     * @param sheets        the workbook's sheets (one unnamed sheet for CSV and MT940)
     * @param sheet         the sheet shown
     * @param rowCount      rows in the sheet
     * @param truncated     true when the sheet has more than the rows returned (at most 200)
     * @param mergedRegions merged regions in A1 notation, e.g. {@code B1:E1}
     */
    public record ImportFileGrid(
            UUID importFileId,
            FileFormat format,
            List<GridSheetView> sheets,
            String sheet,
            int rowCount,
            boolean truncated,
            List<String> mergedRegions,
            List<GridRowView> rows) {
    }

    /** A sheet of a workbook. */
    public record GridSheetView(String name, int position, boolean hidden) {
    }

    /** One row of the grid; blank cells are omitted. */
    public record GridRowView(int row, List<GridCellView> cells) {
    }

    /**
     * One cell.
     *
     * @param column    column letter
     * @param value     the cell as stored: text verbatim, numbers in plain decimal notation, date cells as ISO dates
     * @param canonical {@code ArabicText.canonicalize(value)} (what headers and labels are matched against)
     * @param type      TEXT, NUMBER, DATE, BOOLEAN or ERROR
     */
    public record GridCellView(String column, String value, String canonical, CellType type) {
    }

    /** The type of a grid cell. */
    public enum CellType {
        TEXT,
        NUMBER,
        DATE,
        BOOLEAN,
        ERROR
    }

    /**
     * Body of {@code POST /api/import-files/{id}/spot-check} (optional).
     *
     * @param templateId for a NEEDS_MAPPING file: the DRAFT whose UNVERIFIED preview on this file is to be checked;
     *                   ignored for an UNVERIFIED file (its template is checked)
     */
    public record SpotCheckRequest(UUID templateId) {
    }

    /**
     * A spot check: five rows sampled deterministically (seeded by the file's SHA-256) for a checker who is not the
     * template author; decided through {@code POST /api/approval-requests/{id}/decisions}.
     */
    public record SpotCheckView(
            UUID approvalRequestId,
            ApprovalState state,
            UUID importFileId,
            UUID templateId,
            int templateVersion,
            UUID templateAuthorId,
            List<SpotCheckRowView> rows) {
    }

    /** A sampled row: the raw cells and the canonical line parsed from them. */
    public record SpotCheckRowView(int row, List<GridCellView> cells, StatementLineView line) {
    }
}
