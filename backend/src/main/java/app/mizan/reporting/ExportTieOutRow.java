package app.mizan.reporting;

/**
 * One account of an export's tie-out: what the export carries (net, + = debit) against the account's movement in the
 * period from {@code ledger.fn_account_balances}, less the excluded journals.
 */
public record ExportTieOutRow(String accountCode, String accountName, long exportedMinor, long ledgerMinor,
        long differenceMinor) {
}
