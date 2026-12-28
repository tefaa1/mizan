package app.mizan.ledger;

import java.util.UUID;

/**
 * The ledger's inbox for business events (SPEC 4.3): the one cross-module command bean. A producer calls
 * {@link #submit} inside its own transaction, next to the business change the event describes, so the event commits or
 * rolls back with it; the posting worker (job {@link LedgerJobs#POST_EVENTS}) turns it into a journal later.
 */
public interface BusinessEvents {

    /**
     * Records a business event and wakes the posting worker.
     *
     * <p>Joins the caller's transaction (or starts one). The event's legal entity must be in the current entity scope.
     * Event keys are unique per tenant: submitting a key again is a no-op that returns the id of the event already
     * stored (the first submission wins; corrections are new events such as {@code StatementRevised} or
     * {@code BankMatchReversed}). Wake-up: {@code JobQueue.enqueueOnce("ledger.post-events", <tenant id>, {})}, made
     * race-free by a shared advisory lock that the posting worker's drain takes exclusively (see
     * {@link LedgerJobs#postEventsLockName}).
     *
     * @return the id of the stored event (new or existing)
     * @throws app.mizan.platform.web.DomainException 403 {@code entity_out_of_scope} when the entity is not in scope;
     *         409 {@code business_event_key_conflict} when the key belongs to an event of another type or entity
     * @throws IllegalArgumentException when the payload does not serialize to a JSON object
     */
    UUID submit(BusinessEventDraft draft);
}
