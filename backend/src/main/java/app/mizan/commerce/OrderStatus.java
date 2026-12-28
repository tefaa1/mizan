package app.mizan.commerce;

/**
 * Order status ({@code commerce.v_order.status}): a projection of the store's cancellation and the order's FORWARD
 * shipments, maintained by commerce ({@code docs/spec/commerce.md} section 6.2). Exchanges and return pickups do not
 * change it.
 */
public enum OrderStatus {

    /** Received, no forward shipment yet. */
    OPEN,

    /** At least one forward shipment exists and not all of them are final. */
    SHIPPED,

    DELIVERED,

    PARTIALLY_DELIVERED,

    RETURNED,

    LOST,

    CANCELLED
}
