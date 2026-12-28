package app.mizan.tax.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A VAT or WHT return with its boxes (r2b 6.3 T3). {@code boxMap} = {@code {id, source, lastVerified}};
 * {@code boxes} = {@code [{box, labelEn, labelAr, amountMinor, postings, byTaxCode[{taxCode, amountMinor, postings}]}]};
 * {@code watermark} = {@code {entitySeq, prevEntitySeq, prevPeriodEnd}}; {@code coverage} = {@code {findings,
 * unresolved}}; {@code feeInvoices} = {@code [{feeinvKey, providerCode, status}]}; {@code lines} (with {@code ?box}) =
 * {@code [{postingId, journalId, journalNumber, documentDate, periodCode, accountCode, taxCode, taxRole, taxKey,
 * amountMinor, source{module, type, id, label}}]}; {@code taxPayment} = {@code {paymentId, state}} or null.
 *
 * <p>Contract record of the R2 contracts phase: members after {@code version} were added by lane TAX.
 */
public record VatReturnDetail(
        UUID id,
        String kind,
        String periodCode,
        LocalDate periodStart,
        LocalDate periodEnd,
        String state,
        Long netMinor,
        String currency,
        LocalDate dueOn,
        LocalDate lockedOn,
        LocalDate filedOn,
        String filingReference,
        JsonNode boxMap,
        JsonNode boxes,
        JsonNode watermark,
        JsonNode coverage,
        JsonNode feeInvoices,
        List<JsonNode> lines,
        String nextCursor,
        int version,
        UUID periodId,
        UUID authorityPartyId,
        String snapshotSha256Hex,
        Boolean snapshotVerified,
        Boolean ledgerTiesOut,
        UUID settlementJournalId,
        String paymentOpenItemKey,
        JsonNode taxPayment,
        UUID builtBy,
        UUID reviewedBy,
        UUID lockedBy,
        UUID filedBy,
        LocalDate builtOn) {
}
