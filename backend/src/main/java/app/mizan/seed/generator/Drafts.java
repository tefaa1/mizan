package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.Customer;
import app.mizan.seed.generator.GeneratedWorld.Product;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Mutable working state of {@link WorldGenerator}; frozen into {@link GeneratedWorld} records at the end. */
final class Drafts {

    static final long VAT_BP = 1400;
    static final long SHIPPING_MINOR = 5000;
    static final long FREE_SHIPPING_FROM_MINOR = 100_000;

    private Drafts() {
    }

    static final class LineDraft {
        final Product product;
        int qty;
        long discountMinor;

        LineDraft(Product product, int qty) {
            this.product = product;
            this.qty = qty;
        }

        LineDraft copy() {
            LineDraft c = new LineDraft(product, qty);
            c.discountMinor = discountMinor;
            return c;
        }

        long listMinor() {
            return product.priceMinor() * qty;
        }

        long grossMinor() {
            return listMinor() - discountMinor;
        }

        long vatMinor() {
            return Amounts.vatInGross(grossMinor(), VAT_BP);
        }
    }

    static final class OrderDraft {
        final int creationIndex;
        int number;
        long id;
        LocalDateTime orderedAt;
        Customer customer;
        List<LineDraft> initialLines;
        List<LineDraft> lines;
        LocalDateTime editedAt;
        /** null, "percentage" or "fixed_amount". */
        String discountType;
        String discountCode;
        int discountPercent;
        long fixedDiscountMinor;
        LocalDateTime cancelledAt;
        String providerCode;
        String carrierCode;
        boolean referenceOnly;
        boolean backfilled;
        String tags = "";
        String note;
        ShipmentDraft forward;

        OrderDraft(int creationIndex) {
            this.creationIndex = creationIndex;
        }

        /** Applies the discount to the lines (percentage per line, fixed by largest remainder) and returns them. */
        static void price(List<LineDraft> lines, String discountType, int percent, long fixedMinor) {
            for (LineDraft l : lines) {
                l.discountMinor = 0;
            }
            if ("percentage".equals(discountType)) {
                for (LineDraft l : lines) {
                    l.discountMinor = Amounts.divideHalfUp(l.listMinor() * percent, 100);
                }
            } else if ("fixed_amount".equals(discountType)) {
                long[] weights = lines.stream().mapToLong(LineDraft::listMinor).toArray();
                long[] parts = largestRemainder(fixedMinor, weights);
                for (int i = 0; i < lines.size(); i++) {
                    lines.get(i).discountMinor = parts[i];
                }
            }
        }

        static long subtotal(List<LineDraft> lines) {
            return lines.stream().mapToLong(LineDraft::grossMinor).sum();
        }

        static long shippingFor(long subtotalMinor) {
            return subtotalMinor >= FREE_SHIPPING_FROM_MINOR ? 0 : SHIPPING_MINOR;
        }

        long shippingMinor() {
            return shippingFor(subtotal(lines));
        }

        long totalMinor() {
            long sub = subtotal(lines);
            return sub + shippingFor(sub);
        }

        long initialTotalMinor() {
            long sub = subtotal(initialLines);
            return sub + shippingFor(sub);
        }

        int weightGrams(int packagingGrams) {
            return lines.stream().mapToInt(l -> l.product.grams() * l.qty).sum() + packagingGrams;
        }
    }

    static final class CodChangeDraft {
        final String source;
        final long oldMinor;
        final long newMinor;
        final LocalDateTime at;
        final boolean beforeOutForDelivery;
        final String reason;

        CodChangeDraft(String source, long oldMinor, long newMinor, LocalDateTime at, boolean beforeOfd,
                       String reason) {
            this.source = source;
            this.oldMinor = oldMinor;
            this.newMinor = newMinor;
            this.at = at;
            this.beforeOutForDelivery = beforeOfd;
            this.reason = reason;
        }
    }

    static final class ShipLineDraft {
        final Product product;
        final int qty;
        int deliveredQty;
        final long grossMinor;

        ShipLineDraft(Product product, int qty, long grossMinor) {
            this.product = product;
            this.qty = qty;
            this.deliveredQty = qty;
            this.grossMinor = grossMinor;
        }

        long deliveredGrossMinor() {
            return deliveredQty == qty ? grossMinor : Amounts.divideHalfUp(grossMinor * deliveredQty, qty);
        }
    }

    static final class ShipmentDraft {
        final int creationIndex;
        String awb;
        final OrderDraft order;
        final String providerCode;
        final String carrierCode;
        final String kind;
        String zone;
        int weightGrams;
        long initialCodMinor;
        final List<CodChangeDraft> codChanges = new ArrayList<>();
        String status;
        String returnReason;
        long collectedMinor;
        long refusalFeeMinor;
        LocalDateTime pickupAt;
        LocalDateTime ofdAt;
        LocalDateTime finalAt;
        List<ShipLineDraft> lines = new ArrayList<>();
        List<ShipLineDraft> returnedLines = new ArrayList<>();
        ShipmentDraft related;
        String plantedRole;
        /** Planted charged fees (net of VAT) that replace the contract amount on the provider's statement. */
        final Map<String, Long> feeOverrides = new LinkedHashMap<>();

        ShipmentDraft(int creationIndex, OrderDraft order, String providerCode, String carrierCode, String kind) {
            this.creationIndex = creationIndex;
            this.order = order;
            this.providerCode = providerCode;
            this.carrierCode = carrierCode;
            this.kind = kind;
        }

        LocalDate finalOn() {
            return finalAt.toLocalDate();
        }

        /** The last COD value set before out-for-delivery. */
        long expectedCodMinor() {
            long cod = initialCodMinor;
            for (CodChangeDraft c : codChanges) {
                if (c.beforeOutForDelivery) {
                    cod = c.newMinor;
                }
            }
            return cod;
        }

        /** The COD value the courier showed last (after any change, including one after out-for-delivery). */
        long currentCodMinor() {
            return codChanges.isEmpty() ? initialCodMinor : codChanges.get(codChanges.size() - 1).newMinor;
        }
    }

    /** Largest-remainder split of total by weights; ties break by index (SPEC 2.1). */
    static long[] largestRemainder(long total, long[] weights) {
        long sum = 0;
        for (long w : weights) {
            sum += w;
        }
        long[] parts = new long[weights.length];
        if (sum == 0) {
            return parts;
        }
        long allocated = 0;
        long[] remainders = new long[weights.length];
        for (int i = 0; i < weights.length; i++) {
            long product = total * weights[i];
            parts[i] = Math.floorDiv(product, sum);
            remainders[i] = Math.floorMod(product, sum);
            allocated += parts[i];
        }
        long left = total - allocated;
        while (left > 0) {
            int best = 0;
            for (int i = 1; i < weights.length; i++) {
                if (remainders[i] > remainders[best]) {
                    best = i;
                }
            }
            parts[best]++;
            remainders[best] = -1;
            left--;
        }
        return parts;
    }
}
