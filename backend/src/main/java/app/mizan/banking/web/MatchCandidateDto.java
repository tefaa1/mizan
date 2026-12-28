package app.mizan.banking.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One open item the candidate finder offers for a bank line, ranked by amount delta, business-day distance and
 * narration similarity (PRODUCT 4.2 step 5, the manual path of AI feature B).
 *
 * @param balanceMinor     the item's ledger balance (signed, + = debit)
 * @param availableMinor   what is left after live proposals and unposted approved matches
 * @param amountDeltaMinor |line amount| - |available| (0 = the item alone matches the line)
 * @param dateDistanceBd   business days from the item's opened_on to the line's value date (negative = item later)
 * @param similarity       pg_trgm similarity of the normalized narration and the item's party names, 0..1
 * @param score            the ranking score, 0..1 (higher is better: 0.5 amount closeness + 0.3 date closeness + 0.2
 *                         similarity); ties by openedOn, then openItemKey
 * @param reasons          short machine-readable reasons, e.g. {@code amount_exact}, {@code within_lag}
 * @param amountMinor      what the item could take from the line: its available amount (signed)
 */
public record MatchCandidateDto(
        int rank,
        UUID openItemId,
        String openItemKey,
        String accountKey,
        String accountCode,
        UUID partyId,
        String partyCode,
        LocalDate openedOn,
        long balanceMinor,
        long availableMinor,
        long amountDeltaMinor,
        int dateDistanceBd,
        double similarity,
        double score,
        List<String> reasons,
        long amountMinor) {
}
