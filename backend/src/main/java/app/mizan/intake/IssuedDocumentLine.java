package app.mizan.intake;

import java.time.LocalDate;

/**
 * One issued e-document of the authority portal export (r2b 3.5, ISSUED_DOCUMENTS): {@code type} SALE or RETURN;
 * {@code amountMinor} is the total, negative for a RETURN.
 */
public record IssuedDocumentLine(int lineNo, String currency, String receiptUuid, String receiptNumber,
        String issuedAt, LocalDate issuedOn, String orderReference, String type, long netMinor, long vatMinor,
        long totalMinor, String status) implements R2Line {

    public IssuedDocumentLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        Lines.requireText(receiptUuid, "receiptUuid");
        if (!"SALE".equals(type) && !"RETURN".equals(type)) {
            throw new IllegalArgumentException("type must be SALE or RETURN, was " + type);
        }
        if (netMinor + vatMinor != totalMinor) {
            throw new IllegalArgumentException("netMinor + vatMinor must equal totalMinor");
        }
    }

    @Override
    public LineType lineType() {
        return LineType.DOCUMENT;
    }

    @Override
    public long amountMinor() {
        return "RETURN".equals(type) ? -totalMinor : totalMinor;
    }

    @Override
    public LocalDate txnDate() {
        return issuedOn;
    }

    @Override
    public String reference() {
        return orderReference;
    }

    @Override
    public String description() {
        return receiptNumber;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.ISSUED_DOCUMENTS;
    }

    @Override
    public String baseKey() {
        return "DOC:" + receiptUuid;
    }
}
