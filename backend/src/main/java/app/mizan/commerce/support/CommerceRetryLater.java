package app.mizan.commerce.support;

/**
 * An event that arrived before what it refers to (a fulfillment or a courier event for an order not received yet, a
 * COD change for an unknown AWB): the webhook job fails and backs off, and the next attempt finds the upstream row
 * (docs/spec/commerce.md 8.1).
 */
public class CommerceRetryLater extends RuntimeException {

    public CommerceRetryLater(String message) {
        super(message);
    }
}
