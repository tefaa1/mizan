package app.mizan.reporting;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code GET /api/reports/statement-of-account} (كشف حساب): a party's movements on the courier accounts in a date
 * window with opening, running and closing balances, and the aging of its open Cash-at-courier items. The titles and
 * line labels come in English and Arabic for the bilingual print view.
 */
public record StatementOfAccount(UUID partyId, String partyCode, String partyNameEn, String partyNameAr,
        String titleEn, String titleAr, LocalDate from, LocalDate to, LocalDate asOfDate, String currency,
        long openingBalanceMinor, long closingBalanceMinor, long totalDebitMinor, long totalCreditMinor,
        List<StatementOfAccountLine> lines, List<AgingBucket> aging) {

    public StatementOfAccount {
        lines = List.copyOf(lines);
        aging = List.copyOf(aging);
    }
}
