package app.mizan.reporting.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/reports/financial-statements} (r2b 6.5 R1): profit and loss, balance sheet or cash flow of a Books-mode
 * entity, by report line (catalog {@code reporting/lines/EG-v1.json}). Amounts are minor units of the functional
 * currency: PL revenue lines credit +, the other PL lines debit +; BS assets debit +, liabilities and equity credit +.
 *
 * @param entity      {@code {code, nameEn, nameAr}}
 * @param periods     the {@link #columns} as JSON (contract member of phase C)
 * @param lines       every line of {@link #sections} in order (contract member of phase C)
 * @param unmappedAccounts postable accounts without a report line, shown under the fallback line of their type
 * @param balanced    BS only: assets = liabilities + equity
 * @param openingBalanceClearingMinor BS only: balance of OPENING_BALANCE_CLEARING at the period end (not 0 = partial
 *                    go-live trial balance)
 * @param unreconciledMinor CF only: net change minus the change of cash (0 expected)
 */
public record FinancialStatement(
        String statement,
        JsonNode entity,
        String currency,
        String compare,
        JsonNode periods,
        List<JsonNode> lines,
        List<JsonNode> unmappedAccounts,
        String lang,
        List<FsColumn> columns,
        List<FsSection> sections,
        FsTotals totals,
        LocalDate generatedOn,
        Boolean balanced,
        Long openingBalanceClearingMinor,
        Long unreconciledMinor) {

    /** A column: {@code current} or {@code comparative}; frozen = every period of it is CLOSED. */
    public record FsColumn(String key, UUID fromPeriodId, String fromPeriodCode, UUID toPeriodId, String toPeriodCode,
            boolean frozen) {
    }

    /** Current and comparative amounts (comparative null without a comparative column). */
    public record FsAmounts(long current, Long comparative) {
    }

    public record FsAccount(UUID id, String code, String nameEn, String nameAr) {
    }

    public record FsLine(String code, String nameEn, String nameAr, FsAmounts amounts, List<FsAccount> accounts) {
    }

    public record FsSection(String code, String nameEn, String nameAr, List<FsLine> lines, FsAmounts subtotal) {
    }

    /** PL: netIncome; BS: assets and liabilitiesAndEquity; CF: netChange. */
    public record FsTotals(FsAmounts netIncome, FsAmounts assets, FsAmounts liabilitiesAndEquity, FsAmounts netChange) {
    }
}
