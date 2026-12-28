package app.mizan.ledger;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A business event as a producer submits it (SPEC 4.3).
 *
 * @param entityId      the legal entity whose books the event changes (must be in the current scope)
 * @param eventType     one of {@link BusinessEventTypes} ({@code OrderDelivered}, ...)
 * @param eventKey      idempotency key, {@code Prefix:value} without whitespace ({@code OrderDelivered:<shipmentId>});
 *                      build it with {@link BusinessEventTypes#key}
 * @param documentDate  business date of the economic event (decides the posting period; late if that period is not
 *                      OPEN)
 * @param sourceModule  producing module, lower case ({@code commerce})
 * @param sourceType    producing aggregate ({@code shipment}, {@code statement}, {@code match_group})
 * @param sourceId      id of that aggregate
 * @param payload       the event members of SPEC 4.3: a record, a {@code Map} or a {@code JsonNode} that serializes to a
 *                      JSON object ({@code null} = {@code {}}); amounts are minor units of the entity's functional
 *                      currency unless a {@code currency} member says otherwise
 */
public record BusinessEventDraft(UUID entityId, String eventType, String eventKey, LocalDate documentDate,
        String sourceModule, String sourceType, UUID sourceId, Object payload) {

    private static final Pattern TYPE = Pattern.compile("^[A-Z][A-Za-z0-9]{1,63}$");
    private static final Pattern KEY = Pattern.compile("^[A-Z][A-Za-z0-9]*:\\S+$");
    private static final Pattern MODULE = Pattern.compile("^[a-z][a-z0-9]*$");

    /** Longest accepted event key (the column check allows 200 characters). */
    public static final int MAX_KEY_LENGTH = 200;

    public BusinessEventDraft {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(eventKey, "eventKey");
        Objects.requireNonNull(documentDate, "documentDate");
        Objects.requireNonNull(sourceModule, "sourceModule");
        Objects.requireNonNull(sourceType, "sourceType");
        Objects.requireNonNull(sourceId, "sourceId");
        if (!TYPE.matcher(eventType).matches()) {
            throw new IllegalArgumentException("eventType must be an UpperCamelCase name: " + eventType);
        }
        if (eventKey.length() > MAX_KEY_LENGTH || !KEY.matcher(eventKey).matches()) {
            throw new IllegalArgumentException("eventKey must be 'Prefix:value' without whitespace: " + eventKey);
        }
        if (!MODULE.matcher(sourceModule).matches()) {
            throw new IllegalArgumentException("sourceModule must be a lower-case module name: " + sourceModule);
        }
        if (sourceType.isBlank()) {
            throw new IllegalArgumentException("sourceType must not be blank");
        }
    }

    /**
     * A draft whose key is {@code BusinessEventTypes.key(eventType, sourceId)}, the common case
     * ({@code OrderDelivered:<shipmentId>} with the shipment as the source).
     */
    public static BusinessEventDraft of(UUID entityId, String eventType, LocalDate documentDate, String sourceModule,
            String sourceType, UUID sourceId, Object payload) {
        return new BusinessEventDraft(entityId, eventType, BusinessEventTypes.key(eventType, sourceId), documentDate,
                sourceModule, sourceType, sourceId, payload);
    }
}
