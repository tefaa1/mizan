package app.mizan.settlement;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of the business event {@code StatementRevised} (SPEC 4.3): a re-issued statement (revision n + 1 of the same
 * business key) posts only its difference to the revision it supersedes. Event key {@link #eventKey(UUID)}, document
 * date = the revision's statement date. Lines carry signed deltas per AWB (new minus old COD; per fee type new minus
 * old net and VAT); the ruleset posts them like {@link RemittanceVerified}, and a lower net after the superseded
 * revision was BANKED goes to {@code OVERPAY:{statementKey}}.
 *
 * <p>{@code netDeltaMinor = sum(line COD deltas) - sum(fee deltas net + VAT) + sum(adjustment deltas)}, checked by the
 * constructor. When the superseded revision never posted (it did not foot), settlement submits a full
 * {@link RemittanceVerified} for the revision instead.
 *
 * @param statementId           the revision (intake statement id)
 * @param statementKey          business key, the same for every revision
 * @param supersedesStatementId the revision it replaces
 * @param banked                true when the superseded revision was BANKED (the revision was approved through
 *                              STATEMENT_REVISION)
 * @param lines                 per-AWB deltas; AWBs whose amounts did not change are left out
 * @param netDeltaMinor         new net minus old net
 * @param providerPartyId       statement counterparty; an addition to SPEC 4.3's member list
 * @param providerCode          its party code (for {@code FEEINV:} keys); an addition
 * @param statementDate         the revision's statement date; an addition
 * @param adjustments           adjustment deltas; an addition
 * @param currency              ISO 4217 code of every amount; an addition
 * @param feeInvoiceDate        the statement date of the first revision of this statement key: the fee deltas correct
 *                              that fee invoice, so the pending input VAT is keyed by its month
 *                              ({@code FEEINV:{providerCode}:{feeInvoiceDate|yyyy-MM}}), not the revision's (fix M5)
 */
public record StatementRevised(
        UUID statementId,
        String statementKey,
        UUID supersedesStatementId,
        boolean banked,
        List<RemittanceVerified.Line> lines,
        long netDeltaMinor,
        UUID providerPartyId,
        String providerCode,
        LocalDate statementDate,
        List<RemittanceVerified.Adjustment> adjustments,
        String currency,
        LocalDate feeInvoiceDate) {

    /** A revision whose fee invoice month is its own statement date. */
    public StatementRevised(UUID statementId, String statementKey, UUID supersedesStatementId, boolean banked,
            List<RemittanceVerified.Line> lines, long netDeltaMinor, UUID providerPartyId, String providerCode,
            LocalDate statementDate, List<RemittanceVerified.Adjustment> adjustments, String currency) {
        this(statementId, statementKey, supersedesStatementId, banked, lines, netDeltaMinor, providerPartyId,
                providerCode, statementDate, adjustments, currency, statementDate);
    }

    /** The business event type. */
    public static final String EVENT_TYPE = "StatementRevised";

    public StatementRevised {
        Objects.requireNonNull(statementId, "statementId");
        Objects.requireNonNull(statementKey, "statementKey");
        Objects.requireNonNull(supersedesStatementId, "supersedesStatementId");
        feeInvoiceDate = feeInvoiceDate == null ? statementDate : feeInvoiceDate;
        lines = List.copyOf(lines);
        adjustments = List.copyOf(adjustments);
        long computed = RemittanceVerified.computedNet(lines, adjustments);
        if (computed != netDeltaMinor) {
            throw new IllegalArgumentException("StatementRevised " + statementKey + ": net delta " + netDeltaMinor
                    + " != line and adjustment deltas " + computed);
        }
    }

    /** {@code StatementRevised:{statementId}}. */
    public static String eventKey(UUID statementId) {
        return EVENT_TYPE + ":" + statementId;
    }
}
