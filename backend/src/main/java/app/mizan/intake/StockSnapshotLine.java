package app.mizan.intake;

import java.time.LocalDate;

/** One SKU and location of a stock snapshot (r2b 3.5): payload {@code {sku, location, qtyOnHand}}. */
public record StockSnapshotLine(int lineNo, String currency, LocalDate txnDate, String sku, String location,
        long qtyOnHand) implements R2Line {

    public StockSnapshotLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        Lines.requireText(sku, "sku");
        Lines.requireNotNegative(qtyOnHand, "qtyOnHand");
    }

    @Override
    public LineType lineType() {
        return LineType.STOCK;
    }

    @Override
    public long amountMinor() {
        return 0;
    }

    @Override
    public String reference() {
        return sku;
    }

    @Override
    public String description() {
        return location;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.STOCK_SNAPSHOT;
    }

    @Override
    public String baseKey() {
        return "SKU:" + sku + ":" + (location == null ? "-" : location);
    }
}
