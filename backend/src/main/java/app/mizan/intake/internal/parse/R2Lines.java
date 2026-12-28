package app.mizan.intake.internal.parse;

import app.mizan.intake.AdSpendLine;
import app.mizan.intake.BalanceReportLine;
import app.mizan.intake.CanonicalLine;
import app.mizan.intake.CardLine;
import app.mizan.intake.CashCountLine;
import app.mizan.intake.IssuedDocumentLine;
import app.mizan.intake.LineType;
import app.mizan.intake.MarketplaceLine;
import app.mizan.intake.PayoutLine;
import app.mizan.intake.PayrollLine;
import app.mizan.intake.StatementKind;
import app.mizan.intake.StockSnapshotLine;
import app.mizan.intake.WalletLine;
import app.mizan.intake.internal.template.CanonicalField;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * Row-to-line mapping of the R2 statement kinds (docs/spec/r2a.md 2.8, r2b.md 3.5, r2c.md 3.3). The R1 kinds keep
 * their methods in {@link TemplateParser}.
 */
final class R2Lines {

    /** Dates of issued documents and cash counts are business dates in Cairo (EG pack). */
    static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");

    /** What a parser row offers (implemented by {@code TemplateParser.Row}). */
    interface Cells {

        void fail(CanonicalField field, String code, String message);

        boolean failed();

        String text(CanonicalField field);

        String code(CanonicalField field);

        LocalDate date(CanonicalField field);

        Long amount(CanonicalField field);

        long amountOrZero(CanonicalField field);

        Long integer(CanonicalField field);
    }

    private R2Lines() {
    }

    static CanonicalLine line(StatementKind kind, Cells r, int lineNo, String currency) {
        CanonicalLine line = switch (kind) {
            case CARD -> card(r, lineNo, currency);
            case CASH_COUNT -> cashCount(r, lineNo, currency);
            case PAYROLL -> payroll(r, lineNo, currency);
            case BALANCE_REPORT -> new BalanceReportLine(lineNo, currency, r.date(CanonicalField.EVENT_DATE),
                    r.text(CanonicalField.AWB), r.text(CanonicalField.ORDER_NUMBER),
                    r.text(CanonicalField.STATUS_TEXT), required(r, CanonicalField.AMOUNT));
            case STOCK_SNAPSHOT -> new StockSnapshotLine(lineNo, currency, r.date(CanonicalField.EVENT_DATE),
                    upper(r.text(CanonicalField.SKU)), r.text(CanonicalField.LOCATION),
                    requiredInt(r, CanonicalField.QTY_ON_HAND));
            case ISSUED_DOCUMENTS -> issued(r, lineNo, currency);
            case AD_SPEND -> new AdSpendLine(lineNo, r.date(CanonicalField.EVENT_DATE), r.code(CanonicalField.PLATFORM),
                    r.text(CanonicalField.CAMPAIGN), r.code(CanonicalField.CHANNEL),
                    Math.abs(required(r, CanonicalField.AMOUNT)), currency);
            case WALLET -> wallet(r, lineNo, currency);
            case PAYOUT -> payout(r, lineNo, currency);
            case MARKETPLACE -> marketplace(r, lineNo, currency);
            default -> throw new IllegalArgumentException(kind + " statements are not supported in this release");
        };
        return r.failed() ? null : line;
    }

    private static CardLine card(Cells r, int lineNo, String currency) {
        Long amount = r.amount(CanonicalField.AMOUNT);
        long value = amount != null ? amount
                : Math.subtractExact(r.amountOrZero(CanonicalField.CREDIT), r.amountOrZero(CanonicalField.DEBIT));
        Long original = r.amount(CanonicalField.ORIGINAL_AMOUNT);
        String originalCurrency = r.code(CanonicalField.ORIGINAL_CURRENCY);
        if (original != null && value < 0 && original > 0) {
            original = -original;
        }
        return new CardLine(lineNo, r.date(CanonicalField.BOOKING_DATE), r.date(CanonicalField.VALUE_DATE),
                r.text(CanonicalField.DESCRIPTION), r.text(CanonicalField.REFERENCE), currency, value,
                original == null || originalCurrency == null ? null : original,
                original == null || originalCurrency == null ? null : originalCurrency.toUpperCase(Locale.ROOT));
    }

    private static CashCountLine cashCount(Cells r, int lineNo, String currency) {
        long denomination = requiredInt(r, CanonicalField.DENOMINATION);
        long quantity = requiredInt(r, CanonicalField.QUANTITY);
        if (!r.failed() && "EGP".equals(currency) && !CashCountLine.EGP_DENOMINATIONS.contains(denomination)) {
            r.fail(CanonicalField.DENOMINATION, "invalid_denomination",
                    denomination + " is not an EGP note or coin (minor units)");
        }
        String countedAt = r.text(CanonicalField.COUNTED_AT);
        LocalDate countedOn = null;
        if (countedAt != null) {
            countedOn = dateOf(countedAt);
            if (countedOn == null) {
                r.fail(CanonicalField.COUNTED_AT, "unparseable_date", "'" + countedAt + "' is not an ISO time");
            }
        }
        if (r.failed()) {
            return null;
        }
        return new CashCountLine(lineNo, currency, denomination, quantity, Math.multiplyExact(denomination, quantity),
                r.code(CanonicalField.MONEY_ACCOUNT_CODE), countedAt, countedOn);
    }

    private static PayrollLine payroll(Cells r, int lineNo, String currency) {
        Long headcount = r.integer(CanonicalField.HEADCOUNT);
        PayrollLine line = new PayrollLine(lineNo, currency, r.date(CanonicalField.PAY_DATE),
                r.text(CanonicalField.COST_CENTER), headcount == null ? 0 : headcount.intValue(),
                required(r, CanonicalField.GROSS_AMOUNT), r.amountOrZero(CanonicalField.EMPLOYEE_SI),
                r.amountOrZero(CanonicalField.EMPLOYER_SI), r.amountOrZero(CanonicalField.SALARY_TAX),
                required(r, CanonicalField.NET_AMOUNT));
        if (!r.failed() && !line.identityHolds()) {
            r.fail(CanonicalField.NET_AMOUNT, "payroll_identity", "gross <> net + employee SI + salary tax");
        }
        return line;
    }

    private static IssuedDocumentLine issued(Cells r, int lineNo, String currency) {
        String issuedAt = r.text(CanonicalField.ISSUED_AT);
        LocalDate issuedOn = issuedAt == null ? null : dateOf(issuedAt);
        if (issuedAt != null && issuedOn == null) {
            r.fail(CanonicalField.ISSUED_AT, "unparseable_date", "'" + issuedAt + "' is not an ISO time");
        }
        String type = r.code(CanonicalField.DOCUMENT_TYPE);
        long total = Math.abs(required(r, CanonicalField.TOTAL_AMOUNT));
        long vat = Math.abs(r.amountOrZero(CanonicalField.VAT));
        Long net = r.amount(CanonicalField.NET_AMOUNT);
        if (r.failed()) {
            return null;
        }
        return new IssuedDocumentLine(lineNo, currency, r.text(CanonicalField.DOCUMENT_UUID),
                r.text(CanonicalField.DOCUMENT_NUMBER), issuedAt, issuedOn, r.text(CanonicalField.ORDER_NUMBER),
                type == null ? "SALE" : type.toUpperCase(Locale.ROOT), net == null ? total - vat : Math.abs(net), vat,
                total, r.text(CanonicalField.STATUS_TEXT));
    }

    private static WalletLine wallet(Cells r, int lineNo, String currency) {
        LineType type = lineType(r);
        long net = r.amountOrZero(CanonicalField.NET_AMOUNT);
        long vat = r.amountOrZero(CanonicalField.VAT);
        Long amount = r.amount(CanonicalField.AMOUNT);
        if (r.failed()) {
            return null;
        }
        return new WalletLine(lineNo, type, r.date(CanonicalField.EVENT_DATE), r.text(CanonicalField.ORDER_NUMBER),
                r.text(CanonicalField.AWB), r.code(CanonicalField.CARRIER_CODE), r.text(CanonicalField.TRANSACTION_REF),
                r.code(CanonicalField.FEE_TYPE), net, vat, r.text(CanonicalField.PAYOUT_REF),
                r.amount(CanonicalField.BALANCE_AFTER), currency,
                amount != null ? amount : WalletLine.signed(type, net, vat));
    }

    private static PayoutLine payout(Cells r, int lineNo, String currency) {
        LineType type = lineType(r);
        long gross = r.amountOrZero(CanonicalField.GROSS_AMOUNT);
        long fee = r.amountOrZero(CanonicalField.FEE_AMOUNT);
        long feeVat = r.amountOrZero(CanonicalField.FEE_VAT);
        Long net = r.amount(CanonicalField.NET_AMOUNT);
        if (r.failed()) {
            return null;
        }
        return new PayoutLine(lineNo, type, r.date(CanonicalField.EVENT_DATE), r.text(CanonicalField.ORDER_NUMBER),
                r.text(CanonicalField.TRANSACTION_REF), r.text(CanonicalField.PARENT_TRANSACTION_REF),
                r.text(CanonicalField.CASE_REF), gross, fee, feeVat, net != null ? net : gross - fee - feeVat,
                r.text(CanonicalField.REFERENCE), currency);
    }

    private static MarketplaceLine marketplace(Cells r, int lineNo, String currency) {
        LineType type = lineType(r);
        long gross = r.amountOrZero(CanonicalField.GROSS_AMOUNT);
        long feeNet = r.amountOrZero(CanonicalField.FEE_AMOUNT);
        long feeVat = r.amountOrZero(CanonicalField.FEE_VAT);
        Long amount = r.amount(CanonicalField.AMOUNT);
        Long orderLine = r.integer(CanonicalField.ORDER_LINE_NO);
        Long qty = r.integer(CanonicalField.QUANTITY);
        if (r.failed()) {
            return null;
        }
        return new MarketplaceLine(lineNo, type, r.date(CanonicalField.EVENT_DATE), r.text(CanonicalField.ORDER_NUMBER),
                orderLine == null ? null : orderLine.intValue(), upper(r.text(CanonicalField.SKU)),
                qty == null ? null : qty.intValue(), gross, r.code(CanonicalField.FEE_TYPE), feeNet, feeVat,
                r.text(CanonicalField.REFERENCE), currency,
                amount != null ? amount : MarketplaceLine.signed(type, gross, feeNet, feeVat));
    }

    private static LineType lineType(Cells r) {
        String code = r.code(CanonicalField.LINE_TYPE);
        if (code == null) {
            if (!r.failed()) {
                r.fail(CanonicalField.LINE_TYPE, "missing_value", "The line type is blank");
            }
            return LineType.ADJUSTMENT;
        }
        return LineType.valueOf(code);
    }

    private static long required(Cells r, CanonicalField field) {
        Long value = r.amount(field);
        if (value == null && !r.failed()) {
            r.fail(field, "missing_value", field + " is blank");
        }
        return value == null ? 0 : value;
    }

    private static long requiredInt(Cells r, CanonicalField field) {
        Long value = r.integer(field);
        if (value == null && !r.failed()) {
            r.fail(field, "missing_value", field + " is blank");
        }
        return value == null ? 0 : value;
    }

    private static String upper(String text) {
        return text == null ? null : text.strip().toUpperCase(Locale.ROOT);
    }

    /** The Cairo date of an ISO date-time with offset, or of a plain ISO date. */
    static LocalDate dateOf(String text) {
        try {
            return OffsetDateTime.parse(text.strip()).atZoneSameInstant(CAIRO).toLocalDate();
        } catch (DateTimeParseException e) {
            try {
                return LocalDate.parse(text.strip());
            } catch (DateTimeParseException again) {
                return null;
            }
        }
    }
}
