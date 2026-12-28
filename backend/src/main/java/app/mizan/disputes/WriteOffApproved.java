package app.mizan.disputes;

import java.util.Objects;
import java.util.UUID;

/**
 * Business event payload submitted by disputes when a WRITE_OFF approval completes (SPEC 4.3): event type
 * {@value #EVENT_TYPE}, event key {@code WriteOffApproved:{exceptionId}}, document date = the approval's business date.
 * Posts Dr COD_LOSSES / Cr CASH_AT_COURIER [{@code SHIPMENT:{awb}}] (fees: Dr COD_LOSSES / Cr the fee receivable key).
 * An exception is written off at most once, so the key is per exception.
 *
 * @param exceptionId  the exception written off
 * @param awb          its AWB, null when it has none
 * @param component    what the write-off credits
 * @param amountMinor  amount written off (exposure minus recovered), &gt; 0
 * @param feeType      fee type of a FEE write-off, else null (addition to SPEC 4.3's members)
 * @param providerCode the provider's party code (addition, for the fee receivable key)
 * @param currency     ISO 4217 code of {@code amountMinor} (addition; the entity's functional currency in R1)
 */
public record WriteOffApproved(
        UUID exceptionId,
        String awb,
        RecoveryComponent component,
        long amountMinor,
        String feeType,
        String providerCode,
        String currency) {

    public static final String EVENT_TYPE = "WriteOffApproved";

    public WriteOffApproved {
        Objects.requireNonNull(exceptionId, "exceptionId");
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(providerCode, "providerCode");
        Objects.requireNonNull(currency, "currency");
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amountMinor must be positive: " + amountMinor);
        }
        if ((component == RecoveryComponent.FEE) != (feeType != null)) {
            throw new IllegalArgumentException("feeType is required for FEE write-offs and only for them");
        }
    }

    /** The event key of an exception's write-off. */
    public static String eventKey(UUID exceptionId) {
        return EVENT_TYPE + ":" + exceptionId;
    }
}
