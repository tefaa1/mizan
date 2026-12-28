package app.mizan.commerce;

import java.util.List;

/** Argument checks shared by the {@link CommerceEvent} payload records. */
final class EventChecks {

    private EventChecks() {
    }

    static String awb(String awb) {
        String normalized = Awb.normalize(awb);
        if (normalized == null || !normalized.equals(awb)) {
            throw new IllegalArgumentException("awb must be a normalised AWB: " + awb);
        }
        return awb;
    }

    static String currency(String currency) {
        if (currency == null || !currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be an ISO 4217 code: " + currency);
        }
        return currency;
    }

    static void required(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    static void nonNegative(long amount, String name) {
        if (amount < 0) {
            throw new IllegalArgumentException(name + " must not be negative: " + amount);
        }
    }

    static void split(long gross, long net, long vat, String name) {
        nonNegative(net, name + " net");
        nonNegative(vat, name + " VAT");
        if (gross != net + vat) {
            throw new IllegalArgumentException(name + ": gross " + gross + " != net " + net + " + VAT " + vat);
        }
    }

    static long gross(List<DeliveredLine> lines) {
        long total = 0;
        for (DeliveredLine line : lines) {
            total = Math.addExact(total, line.grossMinor());
        }
        return total;
    }
}
