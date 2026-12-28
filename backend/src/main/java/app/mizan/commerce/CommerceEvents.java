package app.mizan.commerce;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The business events commerce submits to the ledger (SPEC 4.3): event types, key prefixes and the rule that picks the
 * event of a shipment's final state. The SQL twin of {@link #eventTypeFor} is the {@code business_event_type} column of
 * {@code commerce.v_shipment}.
 *
 * <p>Every commerce event is submitted with {@code sourceModule = "commerce"}, {@code sourceType = "shipment"} and
 * {@code sourceId} = the shipment id, in the same transaction as the shipment's final status; the ledger's unique event
 * key makes a replay a no-op.
 */
public final class CommerceEvents {

    public static final String SOURCE_MODULE = "commerce";
    public static final String SOURCE_TYPE_SHIPMENT = "shipment";

    public static final String ORDER_DELIVERED = "OrderDelivered";
    public static final String PARTIAL_DELIVERY = "PartialDelivery";
    public static final String REFUSAL_FEE_COLLECTED = "RefusalFeeCollected";
    public static final String EXCHANGE_DELIVERED = "ExchangeDelivered";
    public static final String RETURN_PICKUP_REFUND_PAID_BY_COURIER = "ReturnPickupRefundPaidByCourier";
    public static final String CASH_COLLECTED = "CashCollected";

    /** Key prefix of {@link #RETURN_PICKUP_REFUND_PAID_BY_COURIER}; every other event's key prefix is its type. */
    public static final String RETURN_PICKUP_REFUND_KEY_PREFIX = "ReturnPickupRefund";

    private CommerceEvents() {
    }

    /** The event key {@code {prefix}:{shipmentId}} of an event type (SPEC 4.3). */
    public static String key(String eventType, UUID shipmentId) {
        Objects.requireNonNull(shipmentId, "shipmentId");
        String prefix = switch (Objects.requireNonNull(eventType, "eventType")) {
            case ORDER_DELIVERED, PARTIAL_DELIVERY, REFUSAL_FEE_COLLECTED, EXCHANGE_DELIVERED, CASH_COLLECTED ->
                    eventType;
            case RETURN_PICKUP_REFUND_PAID_BY_COURIER -> RETURN_PICKUP_REFUND_KEY_PREFIX;
            default -> throw new IllegalArgumentException("Not a commerce event type: " + eventType);
        };
        return prefix + ":" + shipmentId;
    }

    /**
     * The event a shipment's final state produces, if any. Reference-only shipments (ordered before cut-over) never post;
     * a returned parcel posts only a collected refusal fee; LOST, CANCELLED and non-final states post nothing.
     */
    public static Optional<String> eventTypeFor(ShipmentKind kind, ShipmentStatus status, long refusalFeeMinor,
            boolean referenceOnly) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(status, "status");
        if (referenceOnly) {
            return Optional.empty();
        }
        if (status == ShipmentStatus.RETURNED) {
            return refusalFeeMinor > 0 ? Optional.of(REFUSAL_FEE_COLLECTED) : Optional.empty();
        }
        return Optional.ofNullable(switch (status) {
            case DELIVERED -> switch (kind) {
                case FORWARD -> ORDER_DELIVERED;
                case EXCHANGE -> EXCHANGE_DELIVERED;
                case RETURN_PICKUP -> RETURN_PICKUP_REFUND_PAID_BY_COURIER;
                case CASH_COLLECTION -> CASH_COLLECTED;
            };
            case PARTIALLY_DELIVERED -> kind == ShipmentKind.FORWARD ? PARTIAL_DELIVERY : null;
            default -> null;
        });
    }
}
