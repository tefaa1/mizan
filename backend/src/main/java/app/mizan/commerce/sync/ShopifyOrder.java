package app.mizan.commerce.sync;

import static app.mizan.commerce.support.JsonFields.absent;
import static app.mizan.commerce.support.JsonFields.decimal;
import static app.mizan.commerce.support.JsonFields.instant;
import static app.mizan.commerce.support.JsonFields.intValue;
import static app.mizan.commerce.support.JsonFields.malformed;
import static app.mizan.commerce.support.JsonFields.money;
import static app.mizan.commerce.support.JsonFields.moneyOrZero;
import static app.mizan.commerce.support.JsonFields.requiredInstant;
import static app.mizan.commerce.support.JsonFields.requiredText;
import static app.mizan.commerce.support.JsonFields.text;
import static app.mizan.commerce.support.JsonFields.trimmed;

import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.pii.CustomerPii;
import app.mizan.commerce.support.CommerceRejected;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * A Shopify-shaped order body (docs/spec/generator.md 5.1) parsed per docs/spec/commerce.md 7.1-7.2 and 3.3-3.4. Money
 * strings become minor units of the shop currency ({@code RoundingMode.UNNECESSARY}); VAT comes from the order's tax
 * lines; tax codes are resolved by the caller's mapper (country pack and rate).
 */
public record ShopifyOrder(String externalId, String orderNumber, Instant orderedAt, LocalDate orderedOn,
        Instant updatedAt, String currency, PaymentMethod paymentMethod, long subtotalMinor, long discountMinor,
        long shippingGrossMinor, long shippingVatMinor, String shippingTaxCode, long taxMinor, long totalMinor,
        String customerExternalId, CustomerPii customer, String governorate, String city, List<String> tags,
        String note, Instant cancelledAt, String cancelReason, List<Line> lines) {

    private static final Pattern COD = Pattern.compile("(?i)cash on delivery|\\bcod\\b");

    /** An order line. */
    public record Line(int lineNo, String externalId, String sku, String title, int qty, long unitPriceMinor,
            long discountMinor, long grossMinor, long vatMinor, String taxCode, int vatRateBp, Integer grams) {

        public long netMinor() {
            return grossMinor - vatMinor;
        }
    }

    /**
     * Parses an order body.
     *
     * @param zone    the entity's time zone ({@code ordered_on})
     * @param taxCode the output VAT code of a rate in basis points on the order date
     */
    public static ShopifyOrder parse(JsonNode body, ZoneId zone, java.util.function.BiFunction<Integer, LocalDate,
            String> taxCode) {
        if (absent(body) || !body.isObject()) {
            throw malformed("body", "is not a JSON object");
        }
        String externalId = requiredText(body, "id");
        if (externalId.length() > 64) {
            throw malformed("id", "is longer than 64 characters");
        }
        String name = requiredText(body, "name");
        String orderNumber = name.startsWith("#") ? name.substring(1).strip() : name;
        Instant orderedAt = requiredInstant(body, "created_at");
        LocalDate orderedOn = orderedAt.atZone(zone).toLocalDate();
        Instant updatedAt = instant(body, "updated_at");
        if (updatedAt == null) {
            updatedAt = orderedAt;
        }
        String currency = requiredText(body, "currency").toUpperCase(Locale.ROOT);
        String presentment = trimmed(body, "presentment_currency");
        if (presentment != null && !presentment.equalsIgnoreCase(currency)) {
            throw new CommerceRejected("unsupported_presentment_currency",
                    "presentment currency " + presentment + " differs from the shop currency " + currency);
        }
        PaymentMethod paymentMethod = PaymentMethod.PREPAID;
        JsonNode gateways = body.get("payment_gateway_names");
        if (!absent(gateways) && gateways.isArray()) {
            for (JsonNode gateway : gateways) {
                if (COD.matcher(gateway.asString()).find()) {
                    paymentMethod = PaymentMethod.COD;
                }
            }
        }
        List<Line> lines = new ArrayList<>();
        JsonNode items = body.get("line_items");
        if (!absent(items)) {
            if (!items.isArray()) {
                throw malformed("line_items", "is not an array");
            }
            int lineNo = 1;
            for (JsonNode item : items) {
                lines.add(line(item, lineNo++, currency, orderedOn, taxCode));
            }
        }
        long shippingGross = 0;
        long shippingVat = 0;
        Integer shippingRate = null;
        JsonNode shippingLines = body.get("shipping_lines");
        if (!absent(shippingLines) && shippingLines.isArray() && !shippingLines.isEmpty()) {
            for (JsonNode shipping : shippingLines) {
                shippingGross += moneyOrZero(shipping, "price", currency);
                for (JsonNode tax : taxLines(shipping)) {
                    shippingVat += moneyOrZero(tax, "price", currency);
                    if (shippingRate == null) {
                        shippingRate = rateBp(tax);
                    }
                }
            }
        } else {
            shippingGross = moneyOrZero(body, "total_shipping_price", currency);
        }
        int shippingRateBp = shippingRate != null ? shippingRate
                : shippingVat == 0 || lines.isEmpty() ? 0 : lines.getFirst().vatRateBp();
        String shippingTaxCode = taxCode.apply(shippingRateBp, orderedOn);
        long subtotal = money(body, "subtotal_price", currency) != null ? money(body, "subtotal_price", currency)
                : lines.stream().mapToLong(Line::grossMinor).sum();
        long total = money(body, "total_price", currency) != null ? money(body, "total_price", currency)
                : subtotal + shippingGross;
        long tax = money(body, "total_tax", currency) != null ? money(body, "total_tax", currency)
                : lines.stream().mapToLong(Line::vatMinor).sum() + shippingVat;
        if (total != subtotal + shippingGross) {
            throw new CommerceRejected("amounts_do_not_add_up", "total_price " + total + " != subtotal_price "
                    + subtotal + " + shipping " + shippingGross);
        }
        if (shippingVat > shippingGross) {
            throw malformed("shipping_lines", "VAT exceeds the shipping price");
        }
        JsonNode customer = body.get("customer");
        JsonNode address = body.get("shipping_address");
        String first = firstNonNull(trimmed(customer, "first_name"), trimmed(address, "first_name"));
        String last = firstNonNull(trimmed(customer, "last_name"), trimmed(address, "last_name"));
        String phone = firstNonNull(trimmed(customer, "phone"), trimmed(body, "phone"), trimmed(address, "phone"));
        String tagsText = trimmed(body, "tags");
        List<String> tags = tagsText == null ? List.of()
                : Arrays.stream(tagsText.split(",")).map(String::strip).filter(t -> !t.isEmpty()).toList();
        return new ShopifyOrder(externalId, orderNumber, orderedAt, orderedOn, updatedAt, currency, paymentMethod,
                subtotal, moneyOrZero(body, "total_discounts", currency), shippingGross, shippingVat, shippingTaxCode,
                tax, total, absent(customer) ? null : trimmed(customer, "id"), CustomerPii.of(first, last, phone),
                trimmed(address, "province"), trimmed(address, "city"), tags, text(body, "note"),
                instant(body, "cancelled_at"), trimmed(body, "cancel_reason"), List.copyOf(lines));
    }

    private static Line line(JsonNode item, int lineNo, String currency, LocalDate on,
            java.util.function.BiFunction<Integer, LocalDate, String> taxCode) {
        String externalId = trimmed(item, "id");
        String sku = trimmed(item, "sku");
        if (sku == null) {
            sku = "UNKNOWN-" + (externalId == null ? lineNo : externalId);
        }
        sku = sku.toUpperCase(Locale.ROOT);
        if (sku.length() > 64) {
            throw malformed("sku", "is longer than 64 characters");
        }
        String title = trimmed(item, "title");
        Integer qty = intValue(item, "quantity");
        if (qty == null || qty < 1) {
            throw malformed("quantity", "must be positive for " + sku);
        }
        Long price = money(item, "price", currency);
        if (price == null || price < 0) {
            throw malformed("price", "is required for " + sku);
        }
        long discount = 0;
        JsonNode allocations = item.get("discount_allocations");
        if (!absent(allocations) && allocations.isArray() && !allocations.isEmpty()) {
            for (JsonNode allocation : allocations) {
                discount += moneyOrZero(allocation, "amount", currency);
            }
        } else {
            discount = moneyOrZero(item, "total_discount", currency);
        }
        long gross = price * qty - discount;
        if (gross < 0) {
            throw malformed("discount_allocations", "exceed the line price for " + sku);
        }
        long vat = 0;
        Integer rate = null;
        for (JsonNode tax : taxLines(item)) {
            vat += moneyOrZero(tax, "price", currency);
            if (rate == null) {
                rate = rateBp(tax);
            }
        }
        if (vat > gross) {
            throw malformed("tax_lines", "VAT exceeds the line gross for " + sku);
        }
        int rateBp = rate == null ? 0 : rate;
        return new Line(lineNo, externalId, sku, title == null ? sku : title, qty, price, discount, gross, vat,
                taxCode.apply(rateBp, on), rateBp, intValue(item, "grams"));
    }

    private static List<JsonNode> taxLines(JsonNode parent) {
        JsonNode taxLines = parent.get("tax_lines");
        List<JsonNode> out = new ArrayList<>();
        if (!absent(taxLines) && taxLines.isArray()) {
            taxLines.forEach(out::add);
        }
        return out;
    }

    private static Integer rateBp(JsonNode tax) {
        BigDecimal rate = decimal(tax, "rate");
        if (rate == null) {
            return null;
        }
        return rate.multiply(BigDecimal.valueOf(10_000)).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
