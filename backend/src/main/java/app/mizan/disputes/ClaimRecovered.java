package app.mizan.disputes;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Business event payload submitted by disputes when a recovery is allocated (SPEC 4.3): event type
 * {@value #EVENT_TYPE}, event key {@code ClaimRecovered:{recoveryId}}, document date = the recovery's document date.
 * Posts Dr REMITTANCE_IN_TRANSIT [{@code receivableKey}] / Cr CASH_AT_COURIER [{@code SHIPMENT:{awb}}] for COD
 * allocations, Cr COURIER_FEES + INPUT_VAT_PENDING for fee allocations.
 *
 * @param recoveryId    the recovery ({@code disputes.recovery.id})
 * @param claimId       its claim
 * @param providerCode  the provider's party code, e.g. {@code SWIFT}
 * @param kind          how the money came back
 * @param documentDate  date of the provider document
 * @param receivableKey open-item key of the debit, e.g. {@code REMIT:SWIFT:CN-SWC-2026-1187}
 * @param allocations   one per exception recovered, amounts &gt; 0
 * @param currency      ISO 4217 code of every amount (addition to SPEC 4.3's members: amounts are in the claim's
 *                      currency, which is the entity's functional currency in R1)
 */
public record ClaimRecovered(
        UUID recoveryId,
        UUID claimId,
        String providerCode,
        RecoveryKind kind,
        LocalDate documentDate,
        String receivableKey,
        List<Allocation> allocations,
        String currency) {

    public static final String EVENT_TYPE = "ClaimRecovered";

    public ClaimRecovered {
        Objects.requireNonNull(recoveryId, "recoveryId");
        Objects.requireNonNull(claimId, "claimId");
        Objects.requireNonNull(providerCode, "providerCode");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(documentDate, "documentDate");
        Objects.requireNonNull(receivableKey, "receivableKey");
        Objects.requireNonNull(currency, "currency");
        allocations = List.copyOf(Objects.requireNonNull(allocations, "allocations"));
        if (allocations.isEmpty()) {
            throw new IllegalArgumentException("a ClaimRecovered event needs at least one allocation");
        }
    }

    /** The event key of a recovery: one event per recovery. */
    public static String eventKey(UUID recoveryId) {
        return EVENT_TYPE + ":" + recoveryId;
    }

    /** The total allocated, VAT included. */
    public long totalMinor() {
        return allocations.stream().mapToLong(Allocation::amountMinor).sum();
    }

    /**
     * Part of the recovery applied to one exception.
     *
     * @param exceptionId the exception recovered
     * @param awb         its AWB (the {@code SHIPMENT:{awb}} key of COD allocations); null when the exception has none
     * @param component   what the allocation credits
     * @param feeType     fee type of a FEE allocation (DELIVERY, COD_COLLECTION, RETURN, REFUSAL, WEIGHT_SURCHARGE,
     *                    OTHER); null otherwise
     * @param amountMinor amount applied, VAT included, &gt; 0
     * @param vatMinor    the VAT part of {@code amountMinor} (FEE only, else 0)
     * @param feeDate     FEE only, required: the date of the statement that charged the fee (the exception's trigger
     *                    date); the ledger credits the pending input VAT of that month's fee invoice
     *                    ({@code FEEINV:{provider}:{yyyy-MM}}), not of the recovery's month (fix M5). Null otherwise.
     */
    public record Allocation(
            UUID exceptionId,
            String awb,
            RecoveryComponent component,
            String feeType,
            long amountMinor,
            long vatMinor,
            LocalDate feeDate) {

        /** A COD or GOODS allocation (no fee date). */
        public Allocation(UUID exceptionId, String awb, RecoveryComponent component, String feeType, long amountMinor,
                long vatMinor) {
            this(exceptionId, awb, component, feeType, amountMinor, vatMinor, null);
        }

        public Allocation {
            Objects.requireNonNull(exceptionId, "exceptionId");
            Objects.requireNonNull(component, "component");
            if (amountMinor <= 0 || vatMinor < 0 || vatMinor > amountMinor) {
                throw new IllegalArgumentException(
                        "need 0 < amountMinor and 0 <= vatMinor <= amountMinor: " + amountMinor + ", " + vatMinor);
            }
            if ((component == RecoveryComponent.FEE) != (feeType != null)) {
                throw new IllegalArgumentException("feeType is required for FEE allocations and only for them");
            }
            if ((component == RecoveryComponent.FEE) != (feeDate != null)) {
                throw new IllegalArgumentException("feeDate is required for FEE allocations and only for them");
            }
        }
    }
}
