package app.mizan.disputes.internal;

import app.mizan.disputes.RecoveryComponent;
import app.mizan.platform.money.Allocation;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** Pure money splits of recoveries (docs/spec/disputes.md 9.8 and 9.9). */
public final class Splits {

    /** One allocation target, in exception-id order. */
    public record Target(java.util.UUID exceptionId, RecoveryComponent component, long exposureMinor,
            long exposureVatMinor, long amountMinor) {
    }

    private Splits() {
    }

    /** {@code round_half_up(amount * vat / exposure)}, 0 for COD and GOODS. */
    public static long naturalVat(Target t) {
        if (t.component() != RecoveryComponent.FEE || t.exposureMinor() <= 0 || t.exposureVatMinor() <= 0) {
            return 0;
        }
        return new java.math.BigDecimal(BigInteger.valueOf(t.amountMinor()).multiply(
                        BigInteger.valueOf(t.exposureVatMinor())))
                .divide(java.math.BigDecimal.valueOf(t.exposureMinor()), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /**
     * The VAT part of each allocation (9.9). Without a stated VAT (or when the allocations do not cover the whole
     * recovery) each fee allocation carries its natural VAT. When the recovery states {@code recoveryVatMinor > 0} and
     * the allocations cover it, the stated VAT is spread over the fee allocations in proportion to their natural VAT
     * (largest remainder, so the last ones absorb the rounding), each capped at its amount.
     */
    public static long[] vat(List<Target> targets, long recoveryVatMinor, boolean coversRecovery) {
        long[] natural = new long[targets.size()];
        long naturalSum = 0;
        long feeAmount = 0;
        for (int i = 0; i < targets.size(); i++) {
            natural[i] = Math.min(naturalVat(targets.get(i)), targets.get(i).amountMinor());
            naturalSum += natural[i];
            if (targets.get(i).component() == RecoveryComponent.FEE) {
                feeAmount += targets.get(i).amountMinor();
            }
        }
        if (recoveryVatMinor <= 0 || !coversRecovery || naturalSum == 0) {
            return natural;
        }
        long target = Math.min(recoveryVatMinor, feeAmount);
        long[] scaled = Allocation.largestRemainder(target, natural);
        // a share may exceed its amount only in pathological inputs; cap and leave the rest unspread
        for (int i = 0; i < scaled.length; i++) {
            scaled[i] = Math.min(scaled[i], targets.get(i).amountMinor());
        }
        return scaled;
    }

    /**
     * The largest-remainder shares of a lump sum over line weights (9.8): ties break by line order.
     *
     * @throws IllegalArgumentException when the amount exceeds the total weight or the weights are all zero
     */
    public static long[] lumpSum(long amountMinor, long[] weights) {
        long total = 0;
        for (long w : weights) {
            total += w;
        }
        if (total <= 0) {
            throw new IllegalArgumentException("nothing to allocate a lump sum to");
        }
        if (amountMinor > total) {
            throw new IllegalArgumentException("lump sum above the outstanding total");
        }
        return Allocation.largestRemainder(amountMinor, weights);
    }

    /** Indexes of non-zero shares. */
    public static List<Integer> nonZero(long[] shares) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < shares.length; i++) {
            if (shares[i] != 0) {
                out.add(i);
            }
        }
        return out;
    }
}
