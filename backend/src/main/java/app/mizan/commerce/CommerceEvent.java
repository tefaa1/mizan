package app.mizan.commerce;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A business event commerce submits to the ledger (SPEC 4.3). The record components are the payload members (serialised
 * as they are); {@link #eventType()}, {@link #eventKey()} and {@link #documentDate()} fill the other fields of the
 * ledger's {@code BusinessEventDraft} ({@code sourceModule = "commerce"}, {@code sourceType = "shipment"},
 * {@code sourceId} = {@link #shipmentId()}).
 *
 * <p>Amounts are minor units of {@link #currency()} (the order currency, normally the entity's functional currency).
 * {@link #awb()} is the normalised AWB ({@link Awb#normalize}); the Cash-at-courier open-item key is
 * {@code SHIPMENT:{awb}}. Every payload balances by construction: the compact constructors reject an amount set the
 * posting rule could not post.
 */
public sealed interface CommerceEvent permits OrderDelivered, PartialDelivery, RefusalFeeCollected, ExchangeDelivered,
        ReturnPickupRefundPaidByCourier, CashCollected {

    UUID shipmentId();

    /** The normalised AWB. */
    String awb();

    /** The party that settles the COD (courier or aggregator): the party of the {@code SHIPMENT:{awb}} open item. */
    UUID providerPartyId();

    String currency();

    /** SPEC 4.3 event type, one of the {@link CommerceEvents} constants. */
    String eventType();

    /** The business date the event posts on (the shipment's final event date in the entity time zone). */
    LocalDate documentDate();

    /** SPEC 4.3 event key, unique per tenant: {@code {prefix}:{shipmentId}}. */
    default String eventKey() {
        return CommerceEvents.key(eventType(), shipmentId());
    }

    /** The open-item key of the shipment's Cash-at-courier item. */
    default String openItemKey() {
        return Awb.OPEN_ITEM_PREFIX + awb();
    }
}
