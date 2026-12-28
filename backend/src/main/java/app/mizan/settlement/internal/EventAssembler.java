package app.mizan.settlement.internal;

import app.mizan.settlement.FeeType;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.RemittanceVerified;
import app.mizan.settlement.RemittanceVerified.Adjustment;
import app.mizan.settlement.RemittanceVerified.AdjustmentKind;
import app.mizan.settlement.RemittanceVerified.Fee;
import app.mizan.settlement.StatementRevised;
import app.mizan.settlement.internal.Model.Line;
import app.mizan.settlement.internal.Model.PredecessorLine;
import app.mizan.settlement.internal.Model.Statement;
import app.mizan.settlement.internal.StatementSettler.Settled;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Builds the business event payloads of a settled statement (settlement.md 6.11, SPEC 4.3): a full
 * {@link RemittanceVerified}, or the {@link StatementRevised} difference to the revision a re-issue supersedes. Pure.
 *
 * <p>Every PARCEL line posts its COD and its charged fees with the VAT allocated to each fee; ADJUSTMENT lines post as
 * adjustments; OTHER lines post as OTHER adjustments of their amount. A PARCEL line whose printed net disagrees with
 * COD - fees - VAT adds an OTHER adjustment of the difference ({@code PRINTED-NET:{line}}), so the event's net is the
 * statement's printed net, the amount the provider pays (settlement.md D17).
 */
final class EventAssembler {

    /** Reference of the adjustment that carries a printed-net difference. */
    static final String PRINTED_NET = "PRINTED-NET:";

    private EventAssembler() {
    }

    /** What one revision posted: per AWB (or {@code line-n}) the COD and the fees, and its adjustments. */
    record Posted(Map<String, PostedLine> lines, Map<AdjustmentKey, Long> adjustments) {

        long net() {
            long net = 0;
            for (PostedLine line : lines.values()) {
                net += line.codMinor();
                for (long[] fee : line.fees().values()) {
                    net -= fee[0] + fee[1];
                }
            }
            for (long amount : adjustments.values()) {
                net += amount;
            }
            return net;
        }
    }

    /** The posted amounts of one AWB: COD and per fee type {net, VAT}. */
    record PostedLine(String awb, UUID shipmentId, long codMinor, Map<FeeType, long[]> fees) {
    }

    /** Adjustments are compared by kind, reference and open item. */
    record AdjustmentKey(AdjustmentKind kind, String reference, String openItemKey) {
    }

    /** The awb an event carries: the normalized AWB, else {@code line-n}. */
    static String awbOf(Settled line) {
        return line.awbNormalized() != null ? line.awbNormalized() : "line-" + line.line().lineNo();
    }

    // --- RemittanceVerified ----------------------------------------------------------------------------------------

    static RemittanceVerified remittance(Statement st, String providerCode, List<Settled> lines) {
        List<RemittanceVerified.Line> parcels = new ArrayList<>();
        List<Adjustment> adjustments = new ArrayList<>();
        for (Settled s : lines) {
            Line line = s.line();
            if (line.role() == LineRole.PARCEL) {
                List<Fee> fees = new ArrayList<>();
                long identity = line.codMinor();
                for (FeeType type : FeeType.values()) {
                    long net = line.fees().getOrDefault(type, 0L);
                    long vat = s.chargedVat(type);
                    if (net != 0 || vat != 0) {
                        fees.add(new Fee(type, net, vat));
                        identity -= net + vat;
                    }
                }
                parcels.add(new RemittanceVerified.Line(awbOf(s), s.shipment() == null ? null : s.shipment().id(),
                        line.codMinor(), fees));
                if (identity != line.netMinor()) {
                    adjustments.add(new Adjustment(AdjustmentKind.OTHER, line.netMinor() - identity,
                            PRINTED_NET + line.lineNo(), null));
                }
            } else {
                adjustments.add(adjustment(line));
            }
        }
        long net = lines.stream().mapToLong(s -> s.line().netMinor()).sum();
        return new RemittanceVerified(st.id(), st.statementKey(), st.counterpartyId(), providerCode, st.statementDate(),
                net, parcels, adjustments, st.currency());
    }

    /** A full RemittanceVerified from posted amounts (a held statement accepted by a footing decision). */
    static RemittanceVerified remittance(Statement st, String providerCode, Posted posted) {
        List<RemittanceVerified.Line> parcels = new ArrayList<>();
        for (PostedLine line : posted.lines().values()) {
            List<Fee> fees = new ArrayList<>();
            line.fees().forEach((type, amounts) -> fees.add(new Fee(type, amounts[0], amounts[1])));
            parcels.add(new RemittanceVerified.Line(line.awb(), line.shipmentId(), line.codMinor(), fees));
        }
        List<Adjustment> adjustments = new ArrayList<>();
        posted.adjustments().forEach((key, amount) -> adjustments.add(
                new Adjustment(key.kind(), amount, key.reference(), key.openItemKey())));
        return new RemittanceVerified(st.id(), st.statementKey(), st.counterpartyId(), providerCode, st.statementDate(),
                posted.net(), parcels, adjustments, st.currency());
    }

    static Adjustment adjustment(Line line) {
        AdjustmentKind kind = line.role() == LineRole.ADJUSTMENT && line.adjustmentKind() != null
                ? line.adjustmentKind() : AdjustmentKind.OTHER;
        String reference = line.reference() != null ? line.reference()
                : line.description() != null ? line.description() : "LINE-" + line.lineNo();
        return new Adjustment(kind, line.netMinor(), reference, line.openItemKey());
    }

    // --- StatementRevised ------------------------------------------------------------------------------------------

    /** What the current revision posts, in the diff's terms. */
    static Posted posted(List<Settled> lines) {
        Map<String, PostedLine> parcels = new LinkedHashMap<>();
        Map<AdjustmentKey, Long> adjustments = new LinkedHashMap<>();
        for (Settled s : lines) {
            Line line = s.line();
            if (line.role() != LineRole.PARCEL) {
                Adjustment a = adjustment(line);
                adjustments.merge(new AdjustmentKey(a.kind(), a.reference(), a.openItemKey()), a.amountMinor(),
                        Long::sum);
                continue;
            }
            Map<FeeType, long[]> fees = new EnumMap<>(FeeType.class);
            long identity = line.codMinor();
            for (FeeType type : FeeType.values()) {
                long net = line.fees().getOrDefault(type, 0L);
                long vat = s.chargedVat(type);
                if (net != 0 || vat != 0) {
                    fees.put(type, new long[] {net, vat});
                    identity -= net + vat;
                }
            }
            merge(parcels, awbOf(s), s.shipment() == null ? null : s.shipment().id(), line.codMinor(), fees);
            if (identity != line.netMinor()) {
                adjustments.merge(new AdjustmentKey(AdjustmentKind.OTHER, PRINTED_NET + awbOf(s), null),
                        line.netMinor() - identity, Long::sum);
            }
        }
        return new Posted(parcels, adjustments);
    }

    /** What the superseded revision posted (its POSTED settlement lines and its adjustment lines). */
    static Posted posted(List<PredecessorLine> lines, List<Line> adjustmentLines) {
        Map<String, PostedLine> parcels = new LinkedHashMap<>();
        Map<AdjustmentKey, Long> adjustments = new LinkedHashMap<>();
        for (PredecessorLine p : lines) {
            if (p.role() != LineRole.PARCEL) {
                continue;
            }
            String key = p.awbNormalized() != null ? p.awbNormalized() : "line-" + p.lineNo();
            long identity = p.codMinor();
            for (long[] fee : p.fees().values()) {
                identity -= fee[0] + fee[1];
            }
            merge(parcels, key, p.shipmentId(), p.codMinor(), p.fees());
            if (identity != p.netMinor()) {
                adjustments.merge(new AdjustmentKey(AdjustmentKind.OTHER, PRINTED_NET + key, null),
                        p.netMinor() - identity, Long::sum);
            }
        }
        for (Line line : adjustmentLines) {
            Adjustment a = adjustment(line);
            adjustments.merge(new AdjustmentKey(a.kind(), a.reference(), a.openItemKey()), a.amountMinor(), Long::sum);
        }
        return new Posted(parcels, adjustments);
    }

    private static void merge(Map<String, PostedLine> parcels, String key, UUID shipmentId, long cod,
            Map<FeeType, long[]> fees) {
        PostedLine existing = parcels.get(key);
        if (existing == null) {
            Map<FeeType, long[]> copy = new EnumMap<>(FeeType.class);
            fees.forEach((type, amounts) -> copy.put(type, amounts.clone()));
            parcels.put(key, new PostedLine(key, shipmentId, cod, copy));
            return;
        }
        Map<FeeType, long[]> sum = new EnumMap<>(FeeType.class);
        existing.fees().forEach((type, amounts) -> sum.put(type, amounts.clone()));
        fees.forEach((type, amounts) -> sum.merge(type, amounts.clone(),
                (a, b) -> new long[] {a[0] + b[0], a[1] + b[1]}));
        parcels.put(key, new PostedLine(key, existing.shipmentId() != null ? existing.shipmentId() : shipmentId,
                existing.codMinor() + cod, sum));
    }

    /** The difference {@code now - before} as a {@link StatementRevised}; unchanged AWBs and adjustments drop out. */
    static StatementRevised revision(Statement st, String providerCode, UUID supersedes, boolean banked, Posted before,
            Posted now, LocalDate feeInvoiceDate) {
        List<RemittanceVerified.Line> lines = new ArrayList<>();
        List<String> keys = new ArrayList<>(now.lines().keySet());
        before.lines().keySet().stream().filter(k -> !now.lines().containsKey(k)).forEach(keys::add);
        for (String key : keys) {
            PostedLine a = before.lines().get(key);
            PostedLine b = now.lines().get(key);
            long cod = (b == null ? 0 : b.codMinor()) - (a == null ? 0 : a.codMinor());
            List<Fee> fees = new ArrayList<>();
            for (FeeType type : FeeType.values()) {
                long[] old = a == null ? null : a.fees().get(type);
                long[] cur = b == null ? null : b.fees().get(type);
                long net = (cur == null ? 0 : cur[0]) - (old == null ? 0 : old[0]);
                long vat = (cur == null ? 0 : cur[1]) - (old == null ? 0 : old[1]);
                if (net != 0 || vat != 0) {
                    fees.add(new Fee(type, net, vat));
                }
            }
            if (cod != 0 || !fees.isEmpty()) {
                UUID shipment = b != null && b.shipmentId() != null ? b.shipmentId() : a == null ? null : a.shipmentId();
                lines.add(new RemittanceVerified.Line(key, shipment, cod, fees));
            }
        }
        List<Adjustment> adjustments = new ArrayList<>();
        List<AdjustmentKey> adjustmentKeys = new ArrayList<>(now.adjustments().keySet());
        before.adjustments().keySet().stream().filter(k -> !now.adjustments().containsKey(k))
                .forEach(adjustmentKeys::add);
        for (AdjustmentKey key : adjustmentKeys) {
            long delta = now.adjustments().getOrDefault(key, 0L) - before.adjustments().getOrDefault(key, 0L);
            if (delta != 0) {
                adjustments.add(new Adjustment(key.kind(), delta, key.reference(), key.openItemKey()));
            }
        }
        return new StatementRevised(st.id(), st.statementKey(), Objects.requireNonNull(supersedes), banked, lines,
                now.net() - before.net(), st.counterpartyId(), providerCode, st.statementDate(), adjustments,
                st.currency(), feeInvoiceDate);
    }
}
