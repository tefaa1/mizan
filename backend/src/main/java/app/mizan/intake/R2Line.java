package app.mizan.intake;

/**
 * The canonical lines of the R2 statement kinds (docs/spec/r2a.md 2.8, r2b.md 3.5, r2c.md 3.3): one record per kind.
 * They live in this package next to the R1 records because the sealed hierarchy must stay in one package (r2c names
 * {@code app.mizan.intake.lines}; recorded in docs/spec/r2-com-notes.md).
 */
public sealed interface R2Line extends CanonicalLine
        permits CardLine, CashCountLine, PayrollLine, BalanceReportLine, StockSnapshotLine, IssuedDocumentLine,
        WalletLine, PayoutLine, MarketplaceLine, AdSpendLine {

    /** The kind of the statement this line belongs to. */
    StatementKind kind();

    /** {@code line_key} before repeat suffixes (docs/spec/intake.md 8.6). */
    String baseKey();
}
