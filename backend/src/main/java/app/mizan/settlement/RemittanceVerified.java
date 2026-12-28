package app.mizan.settlement;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of the business event {@code RemittanceVerified} (SPEC 4.3), submitted by settlement through
 * {@code BusinessEvents.submit} with event key {@link #eventKey(UUID)}, document date = statement date, source
 * {@code settlement / statement / statementId}. The EG ruleset posts: Dr REMITTANCE_IN_TRANSIT {@code netMinor}
 * [{@code REMIT:{statementKey}}] (a negative net: Cr PROVIDER_PAYABLE [{@code PROVIDER_AP:{statementKey}}]); Dr
 * COURIER_FEES per fee type; Dr INPUT_VAT_PENDING [{@code FEEINV:{providerCode}:{yyyy-mm}}]; Cr CASH_AT_COURIER the COD
 * per AWB [{@code SHIPMENT:{awb}}, overflow {@code OVERPAY:{statementKey}}]; adjustments against their
 * {@code openItemKey}.
 *
 * <p>The journal balances by construction: {@code netMinor = sum(line COD) - sum(fee net + fee VAT) +
 * sum(adjustments)}, checked by the constructor.
 *
 * @param statementId    intake statement id
 * @param statementKey   {@code {providerCode}:{statementRef}}
 * @param providerPartyId statement counterparty (courier or aggregator)
 * @param providerCode   its party code
 * @param statementDate  document date
 * @param netMinor       signed net the provider owes (negative: the merchant owes the provider)
 * @param lines          parcel lines, one per AWB line of the statement
 * @param adjustments    adjustment lines of the statement
 * @param currency       ISO 4217 code of every amount (the entity's functional currency in R1); an addition to SPEC
 *                       4.3's member list
 */
public record RemittanceVerified(
        UUID statementId,
        String statementKey,
        UUID providerPartyId,
        String providerCode,
        LocalDate statementDate,
        long netMinor,
        List<Line> lines,
        List<Adjustment> adjustments,
        String currency,
        @JsonInclude(JsonInclude.Include.NON_NULL) SettlementTarget settlementTarget) {

    /** R1 shape: no settlement target (the money goes to REMITTANCE_IN_TRANSIT). */
    public RemittanceVerified(UUID statementId, String statementKey, UUID providerPartyId, String providerCode,
            LocalDate statementDate, long netMinor, List<Line> lines, List<Adjustment> adjustments, String currency) {
        this(statementId, statementKey, providerPartyId, providerCode, statementDate, netMinor, lines, adjustments,
                currency, null);
    }

    /** The same event with an OWN_RIDERS settlement target (r2a 4.2: Dr the cash box instead of REMITTANCE_IN_TRANSIT). */
    public RemittanceVerified withTarget(SettlementTarget target) {
        return new RemittanceVerified(statementId, statementKey, providerPartyId, providerCode, statementDate, netMinor,
                lines, adjustments, currency, target);
    }

    /** The business event type. */
    public static final String EVENT_TYPE = "RemittanceVerified";

    public RemittanceVerified {
        Objects.requireNonNull(statementId, "statementId");
        Objects.requireNonNull(statementKey, "statementKey");
        Objects.requireNonNull(statementDate, "statementDate");
        lines = List.copyOf(lines);
        adjustments = List.copyOf(adjustments);
        long computed = computedNet(lines, adjustments);
        if (computed != netMinor) {
            throw new IllegalArgumentException(
                    "RemittanceVerified " + statementKey + ": net " + netMinor + " != lines and adjustments " + computed);
        }
    }

    /** {@code RemittanceVerified:{statementId}}: unique per tenant in the ledger's inbox, so a retry is a no-op. */
    public static String eventKey(UUID statementId) {
        return EVENT_TYPE + ":" + statementId;
    }

    /** sum(line COD) - sum(fee net + VAT) + sum(adjustments). */
    static long computedNet(List<Line> lines, List<Adjustment> adjustments) {
        long net = 0;
        for (Line line : lines) {
            net = Math.addExact(net, line.codMinor());
            for (Fee fee : line.fees()) {
                net = Math.subtractExact(net, Math.addExact(fee.netMinor(), fee.vatMinor()));
            }
        }
        for (Adjustment adjustment : adjustments) {
            net = Math.addExact(net, adjustment.amountMinor());
        }
        return net;
    }

    /**
     * One parcel line.
     *
     * @param awb        AWB as printed (the open-item key value is its canonical form)
     * @param shipmentId matched shipment, null when unmatched or matched to a go-live item only
     * @param codMinor   COD credited, signed (negative: a refund the provider paid out on a return pickup)
     * @param fees       charged fees, one entry per fee type with a non-zero amount
     */
    public record Line(String awb, UUID shipmentId, long codMinor, List<Fee> fees) {

        public Line {
            fees = List.copyOf(fees);
        }
    }

    /** A charged fee: amount net of VAT and the VAT on it. */
    public record Fee(FeeType feeType, long netMinor, long vatMinor) {

        public Fee {
            Objects.requireNonNull(feeType, "feeType");
        }
    }

    /**
     * An adjustment line.
     *
     * @param amountMinor signed, + adds to the net the provider pays
     * @param reference   the statement's reference text (claim number, earlier statement ref)
     * @param openItemKey the open item it settles, e.g. {@code PROVIDER_AP:{statementKey}}; null for OTHER
     */
    public record Adjustment(AdjustmentKind kind, long amountMinor, String reference, String openItemKey) {

        public Adjustment {
            Objects.requireNonNull(kind, "kind");
        }
    }

    /** Kinds of statement adjustments. */
    public enum AdjustmentKind {

        /** A claim recovery paid as a statement line (disputes' recovery kind STATEMENT_ADJUSTMENT). */
        CLAIM_RECOVERY,

        /** The provider offsets an earlier negative net ({@code PROVIDER_AP:{statementKey}}). */
        PROVIDER_AP_OFFSET,

        /** Anything else (account fees, rounding); the ruleset decides the account. */
        OTHER
    }
}
