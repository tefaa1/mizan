package app.mizan.disputes;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * One exception a producer wants raised (SPEC 4.2), carried by {@link RaiseExceptions}. Disputes deduplicates by
 * {@code (entityId, evidenceKey)}: raising a key that exists (in any state, DISMISSED included) changes nothing. The
 * producer states facts only; disputes computes the claimable amount and the deadline from
 * {@code settlement.v_contract_terms} (liability rule and claim window of the type, provider calendar).
 *
 * <p>Evidence keys are {@code TYPE:PROVIDERCODE:...} without spaces, for example
 * {@code FEE_OVERCHARGE:NILE:NE-20261104:NE7204107783:DELIVERY}, {@code SHORT_COLLECTION:NILE:NE7204109141} or
 * {@code DELIVERED_NOT_REMITTED:SWIFT:SW40319948} (docs/spec/generator.md section 7).
 *
 * <p>{@code evidence} is a JSON object (null = {@code {}}) rendered into the evidence pack and its CSV. Recognized
 * members (docs/spec/disputes.md section 5.2): {@code rows} (array of {@code {"source": "STATEMENT_LINE" |
 * "COURIER_STATUS" | "BANK_LINE" | "CONTRACT", "reference": "NE-20261104#12", "fields": {"column": "text", ...}}}, the
 * rows cited, in order), {@code feeType} (fee exceptions: DELIVERY, COD_COLLECTION, RETURN, REFUSAL,
 * WEIGHT_SURCHARGE, OTHER), {@code vatMinor} (the VAT part of the exposure of fee exceptions), {@code summaryEn} /
 * {@code summaryAr} (one line each), and type-specific facts such as {@code chargedMinor}, {@code expectedMinor},
 * {@code deliveredOn} or {@code weightGrams}.
 *
 * @param entityId         the legal entity the exception belongs to
 * @param type             what was detected
 * @param evidenceKey      deduplication key (1-300 characters, no surrounding blanks)
 * @param providerPartyId  the provider the exception is held against (party of kind PROVIDER; BANK for STATEMENT_GAP)
 * @param shipmentId       commerce shipment concerned, if any
 * @param awb              air waybill concerned, if any (no spaces)
 * @param statementId      intake statement the exception was detected on, if any
 * @param statementLineIds intake statement lines cited as evidence, in citation order (null = none)
 * @param exposureMinor    money at stake in minor units, &gt;= 0 (fee exceptions: net + VAT; 0 = informational)
 * @param currency         ISO 4217 code of {@code exposureMinor}
 * @param triggerDate      business date the claim window counts from (delivery date, statement date, ...)
 * @param evidence         producer evidence, a JSON object (null = {})
 */
public record ExceptionDraft(
        UUID entityId,
        ExceptionType type,
        String evidenceKey,
        UUID providerPartyId,
        UUID shipmentId,
        String awb,
        UUID statementId,
        List<UUID> statementLineIds,
        long exposureMinor,
        String currency,
        LocalDate triggerDate,
        JsonNode evidence) {

    /** Upper bound of {@link #evidenceKey()}'s length ({@code exception_item_evidence_key_check}). */
    public static final int MAX_EVIDENCE_KEY_LENGTH = 300;

    public ExceptionDraft {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(evidenceKey, "evidenceKey");
        Objects.requireNonNull(providerPartyId, "providerPartyId");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(triggerDate, "triggerDate");
        if (evidenceKey.isBlank() || !evidenceKey.equals(evidenceKey.strip())
                || evidenceKey.length() > MAX_EVIDENCE_KEY_LENGTH) {
            throw new IllegalArgumentException("evidenceKey must be 1-" + MAX_EVIDENCE_KEY_LENGTH
                    + " characters without surrounding blanks: '" + evidenceKey + "'");
        }
        if (exposureMinor < 0) {
            throw new IllegalArgumentException("exposureMinor must not be negative: " + exposureMinor);
        }
        if (!currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be an upper-case ISO 4217 code: " + currency);
        }
        if (awb != null && (awb.isEmpty() || awb.chars().anyMatch(Character::isWhitespace))) {
            throw new IllegalArgumentException("awb must be non-empty and contain no whitespace: '" + awb + "'");
        }
        statementLineIds = statementLineIds == null ? List.of() : List.copyOf(statementLineIds);
        if (evidence != null && !evidence.isObject()) {
            throw new IllegalArgumentException("evidence must be a JSON object");
        }
    }
}
