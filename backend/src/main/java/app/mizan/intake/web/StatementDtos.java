package app.mizan.intake.web;

import app.mizan.intake.CanonicalLine;
import app.mizan.intake.LineType;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementState;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.platform.web.CursorPage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Response bodies of {@code /api/statements} (SPEC 5.4, screen 9). Amounts are minor units of {@code currency}. */
public final class StatementDtos {

    private StatementDtos() {
    }

    /**
     * A statement revision.
     *
     * @param statementKey            {@code {providerCode}:{statementRef}}, e.g. {@code SWIFT:SWF-2026-10}
     * @param supersedesStatementId   the previous revision, null for revision 1
     * @param supersededByStatementId the next revision, if one exists (also while it is PENDING)
     * @param declaredNetMinor        the net the counterparty declares, null when the layout declares none
     * @param computedNetMinor        the sum of the lines' amounts
     * @param linesHash               SHA-256 over the sorted line hashes
     * @param publishedAt             null while PENDING or REJECTED
     */
    public record StatementView(
            UUID id,
            UUID entityId,
            UUID importFileId,
            StatementKind kind,
            UUID counterpartyPartyId,
            String statementRef,
            String statementKey,
            LocalDate periodStart,
            LocalDate periodEnd,
            LocalDate statementDate,
            String accountRef,
            int revision,
            UUID supersedesStatementId,
            UUID supersededByStatementId,
            StatementState state,
            OracleMethod oracleMethod,
            String currency,
            Long openingBalanceMinor,
            Long closingBalanceMinor,
            Long declaredNetMinor,
            long computedNetMinor,
            int lineCount,
            String linesHash,
            Instant publishedAt,
            Instant stateChangedAt) {
    }

    /**
     * {@code GET /api/statements/{id}}: the header, the declared and computed totals, and one page of lines (keyset on
     * {@code line_no}).
     */
    public record StatementDetail(
            StatementView statement,
            Map<DeclaredTotal, Long> declaredTotals,
            Map<DeclaredTotal, Long> computedTotals,
            CursorPage<StatementLineView> lines) {
    }

    /**
     * A statement line: the columns of {@code v_statement_line} and the canonical line itself.
     *
     * @param id        null in previews (the line is not stored)
     * @param lineKey   identity of the line within its business key (revisions are diffed on it)
     * @param sourceRow row in the source file
     * @param line      the canonical line of its kind (JSON discriminator {@code kind})
     */
    public record StatementLineView(
            UUID id,
            int lineNo,
            LineType lineType,
            String lineKey,
            Integer sourceRow,
            LocalDate txnDate,
            LocalDate valueDate,
            String reference,
            String awb,
            String carrierCode,
            long amountMinor,
            String currency,
            String description,
            CanonicalLine line) {
    }

    /**
     * {@code GET /api/statements/{id}/diff}: what a revision changed against the previous one (or {@code against}):
     * lines compared by {@code lineKey}, one page of changes (keyset on {@code lineKey}).
     */
    public record StatementDiffView(
            StatementView statement,
            StatementView previous,
            DiffSummaryView summary,
            CursorPage<LineChangeView> changes) {
    }

    /**
     * Counts of the diff and the net effect.
     *
     * @param netDeltaMinor computed net of the revision minus that of the previous one (what "only the difference
     *                      posts" posts)
     */
    public record DiffSummaryView(int added, int removed, int changed, int unchanged, long netDeltaMinor,
            String currency) {
    }

    /** One changed line: ADDED (only {@code after}), REMOVED (only {@code before}) or CHANGED (both). */
    public record LineChangeView(
            String lineKey,
            ChangeType change,
            StatementLineView before,
            StatementLineView after,
            List<FieldChangeView> fields) {
    }

    /** Kind of a line change. */
    public enum ChangeType {
        ADDED,
        REMOVED,
        CHANGED
    }

    /**
     * One changed value of a CHANGED line.
     *
     * @param path   JSON pointer into the canonical line, e.g. {@code /netMinor} or {@code /fees/0/amountMinor}
     * @param before the old value as JSON text
     * @param after  the new value as JSON text
     */
    public record FieldChangeView(String path, String before, String after) {
    }
}
