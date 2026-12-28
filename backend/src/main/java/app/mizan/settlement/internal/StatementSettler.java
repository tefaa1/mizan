package app.mizan.settlement.internal;

import app.mizan.settlement.ContractTerms;
import app.mizan.settlement.FeeType;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.MatchMethod;
import app.mizan.settlement.SettlementExceptionType;
import app.mizan.settlement.internal.FeeAuditor.FeeCheck;
import app.mizan.settlement.internal.FeeAuditor.Overcharge;
import app.mizan.settlement.internal.Model.CodChange;
import app.mizan.settlement.internal.Model.Line;
import app.mizan.settlement.internal.Model.PriorLine;
import app.mizan.settlement.internal.Model.Shipment;
import app.mizan.settlement.internal.Model.ShipmentLine;
import app.mizan.settlement.internal.Model.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The pure heart of {@code settlement.process-statement} (docs/spec/settlement.md 6.3-6.10): matches every line of one
 * statement to a shipment, audits its fees against the contract, explains its COD, finds duplicates and unknown
 * parcels, records the lag sample and checks the footing. No database, no clock: {@link Inputs} carries everything the
 * handler loaded, so the same code runs on generator data in unit tests.
 */
final class StatementSettler {

    private StatementSettler() {
    }

    /** A contract version in force: what pricing and tolerances need. */
    record Pricing(UUID contractId, UUID partyId, String partyCode, ContractTerms terms, UUID calendarId) {
    }

    /** Contract lookup: the version of {@code partyId}'s contract in force on {@code date}, null when none. */
    @FunctionalInterface
    interface Contracts {
        Pricing inForce(UUID partyId, LocalDate date);
    }

    /** Business days between two dates in a calendar (null = the entity's calendar). */
    @FunctionalInterface
    interface BusinessDays {
        int between(UUID calendarId, LocalDate from, LocalDate to);
    }

    /**
     * Everything one statement's settlement reads.
     *
     * @param providerCode          the counterparty's party code (evidence keys)
     * @param aggregator            the counterparty is an AGGREGATOR (lines are priced with the named carrier)
     * @param shipments             shipments whose AWB or order number appears on the statement (any provider)
     * @param codChanges            {@code commerce.v_cod_change} rows by shipment
     * @param shipmentLines         {@code commerce.v_shipment_line} rows by shipment
     * @param openShipmentKeys      open {@code SHIPMENT:} item keys of {@code ledger.v_open_item} for the AWBs
     * @param partyIdsByCode        PROVIDER party ids by code (carriers of aggregator lines)
     * @param priorLines            current (HELD/POSTED) lines of the provider on other statement keys, same AWBs
     * @param shipmentsInOtherChains shipments that already have a current line on another statement key
     * @param predecessorLags       lag samples of the superseded revision by normalized AWB (a revision keeps them)
     */
    record Inputs(Statement statement, String providerCode, boolean aggregator, List<Line> lines,
            Collection<Shipment> shipments, Map<UUID, List<CodChange>> codChanges,
            Map<UUID, List<ShipmentLine>> shipmentLines, Set<String> openShipmentKeys, Map<String, UUID> partyIdsByCode,
            Contracts contracts, List<PriorLine> priorLines, Set<UUID> shipmentsInOtherChains,
            Map<String, Integer> predecessorLags, BusinessDays businessDays) {
    }

    /** One exception found on the statement (line level, or the statement's footing). */
    record Finding(SettlementExceptionType type, String evidenceKey, UUID shipmentId, String awb,
            List<UUID> statementLineIds, long exposureMinor, Map<String, Object> evidence) {

        Finding {
            statementLineIds = List.copyOf(statementLineIds);
        }
    }

    /** The settled form of one statement line: every column of {@code settlement.settlement_line}. */
    record Settled(Line line, MatchMethod method, Shipment shipment, String awbNormalized, UUID carrierPartyId,
            UUID contractId, Map<FeeType, FeeCheck> fees, long chargedFeesMinor, Long expectedFeesMinor,
            long chargedVatMinor, Long expectedVatMinor, Long expectedCodMinor, Long varianceMinor,
            List<SettlementExceptionType> exceptionTypes, LocalDate deliveredOn, Integer remitLagBd) {

        /** Charged VAT allocated to a fee type (0 when none). */
        long chargedVat(FeeType type) {
            FeeCheck check = fees.get(type);
            return check == null ? 0 : check.chargedVat();
        }

        boolean matched() {
            return shipment != null;
        }
    }

    /** The settlement of a statement. */
    record Result(List<Settled> lines, List<Finding> findings, long computedNetMinor, Long declaredNetMinor,
            long footingToleranceMinor, boolean foots, Pricing counterpartyContract) {

        int matchedCount() {
            return (int) lines.stream().filter(l -> l.method() != MatchMethod.NONE
                    || l.line().role() != LineRole.PARCEL).count();
        }

        int unmatchedCount() {
            return (int) lines.stream().filter(l -> l.method() == MatchMethod.NONE
                    && l.line().role() == LineRole.PARCEL).count();
        }
    }

    // --- settle ------------------------------------------------------------------------------------------------------

    static Result settle(Inputs in) {
        Statement st = in.statement();
        Pricing counterparty = in.contracts().inForce(st.counterpartyId(), st.statementDate());
        Map<String, Shipment> byAwb = new HashMap<>();
        Map<String, Shipment> byNormalized = new HashMap<>();
        for (Shipment s : in.shipments()) {
            byAwb.putIfAbsent(s.awb(), s);
            byNormalized.putIfAbsent(s.awbNormalized(), s);
        }
        Map<String, List<PriorLine>> prior = new HashMap<>();
        for (PriorLine p : in.priorLines()) {
            if (p.awbNormalized() != null) {
                prior.computeIfAbsent(p.awbNormalized(), k -> new ArrayList<>()).add(p);
            }
        }
        List<Settled> settled = new ArrayList<>();
        List<Finding> findings = new ArrayList<>();
        Map<String, Map<FeeType, UUID>> chargedInStatement = new HashMap<>();
        for (Line line : in.lines()) {
            settled.add(settleLine(in, line, counterparty, byAwb, byNormalized, prior, chargedInStatement, findings));
        }
        long computed = 0;
        for (Line line : in.lines()) {
            computed = Math.addExact(computed, line.netMinor());
        }
        Long declared = st.declaredNetMinor();
        long tolerance = counterparty == null || counterparty.terms().tolerance() == null ? 0
                : counterparty.terms().tolerance().minor();
        boolean foots = declared == null || Math.abs(declared - computed) <= tolerance;
        if (!foots) {
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("declaredMinor", declared);
            evidence.put("computedMinor", computed);
            evidence.put("differenceMinor", declared - computed);
            evidence.put("toleranceMinor", tolerance);
            evidence.put("summaryEn", "The statement footer shows " + declared + " but its lines add up to " + computed
                    + " (minor units).");
            evidence.put("summaryAr", "إجمالي الكشف " + declared + " بينما مجموع السطور " + computed + ".");
            findings.add(new Finding(SettlementExceptionType.STATEMENT_DOES_NOT_FOOT,
                    "STATEMENT_DOES_NOT_FOOT:" + st.statementKey(), null, null, List.of(),
                    Math.max(0, declared - computed), evidence));
        }
        return new Result(settled, findings, computed, declared, tolerance, foots, counterparty);
    }

    private static Settled settleLine(Inputs in, Line line, Pricing counterparty, Map<String, Shipment> byAwb,
            Map<String, Shipment> byNormalized, Map<String, List<PriorLine>> prior,
            Map<String, Map<FeeType, UUID>> chargedInStatement, List<Finding> findings) {
        Statement st = in.statement();
        if (line.role() != LineRole.PARCEL) {
            FeeAuditor.Result vat = FeeAuditor.audit(line.fees(), line.vatMinor(), null, null,
                    counterparty == null ? null : counterparty.terms().vatRateBp(), FeeSchedule.mode(terms(counterparty)),
                    null, null, null);
            return new Settled(line, MatchMethod.NONE, null, line.awbNormalized(), null, null, vat.fees(),
                    vat.chargedFeesMinor(), null, vat.chargedVatMinor(), null, null, null, List.of(), null, null);
        }
        // 6.3 matching
        MatchMethod method = MatchMethod.NONE;
        Shipment shipment = null;
        Shipment exact = line.awb() == null ? null : byAwb.get(line.awb());
        Shipment normalized = line.awbNormalized() == null ? null : byNormalized.get(line.awbNormalized());
        if (exact != null && st.counterpartyId().equals(exact.providerPartyId())) {
            method = MatchMethod.EXACT_AWB;
            shipment = exact;
        } else if (normalized != null && st.counterpartyId().equals(normalized.providerPartyId())) {
            method = MatchMethod.NORMALIZED_AWB;
            shipment = normalized;
        } else if (line.orderDigits() != null && (line.awbNormalized() == null || normalized == null)) {
            shipment = byOrderNumber(in, line);
            if (shipment != null) {
                method = MatchMethod.ORDER_NUMBER;
            }
        }
        if (shipment == null && line.awb() != null && (in.openShipmentKeys().contains("SHIPMENT:" + line.awb())
                || in.openShipmentKeys().contains("SHIPMENT:" + line.awbNormalized()))) {
            method = MatchMethod.OPEN_ITEM;
        }
        String awbNormalized = shipment != null ? shipment.awbNormalized() : line.awbNormalized();
        UUID carrier;
        if (in.aggregator()) {
            UUID named = line.carrierCode() == null ? null : in.partyIdsByCode().get(line.carrierCode());
            carrier = named != null ? named : shipment == null ? null : shipment.carrierPartyId();
        } else {
            carrier = st.counterpartyId();
        }

        // 6.4 contract selection and 6.5/6.6 fee audit (matched shipments only, D11)
        Pricing pricing = null;
        Long aggregatorFee = null;
        String zone = null;

        if (shipment != null) {
            LocalDate date = shipment.pickedUpOn() != null ? shipment.pickedUpOn()
                    : line.eventDate() != null ? line.eventDate() : st.statementDate();
            UUID pricingParty = in.aggregator() ? carrier : st.counterpartyId();
            pricing = pricingParty == null ? null : in.contracts().inForce(pricingParty, date);
            if (pricing != null && in.aggregator()) {
                Pricing own = in.contracts().inForce(st.counterpartyId(), date);
                aggregatorFee = own == null ? null : own.terms().aggregatorFeeMinor();
                if (aggregatorFee == null) {
                    pricing = null;
                }
            }
            if (pricing != null && !pricing.terms().currency().equals(st.currency())) {

                pricing = null;
            }
            if (pricing != null) {
                zone = FeeSchedule.zone(pricing.terms(), shipment.zone(), shipment.governorate(), line.zone());
            }
        }
        ContractTerms terms = terms(pricing);
        Pricing vatSource = pricing != null ? pricing : counterparty;
        String feeStatus = shipment == null ? line.status() : expectationStatus(shipment, line);
        String returnReason = shipment != null && shipment.returnReason() != null ? shipment.returnReason()
                : line.returnReason();
        Map<FeeType, Long> expected = terms == null ? null
                : FeeSchedule.expected(terms, aggregatorFee, shipment.kind(), feeStatus, returnReason, zone,
                        shipment.declaredWeightGrams(), line.codMinor());
        FeeAuditor.Result audit = FeeAuditor.audit(line.fees(), line.vatMinor(), expected, terms,
                vatSource == null ? null : vatSource.terms().vatRateBp(), FeeSchedule.mode(terms(vatSource)), zone,
                shipment == null ? null : shipment.declaredWeightGrams(), line.weightGrams());

        List<SettlementExceptionType> types = new ArrayList<>();
        String awbKey = awbNormalized != null ? awbNormalized : "line-" + line.lineNo();
        String prefix = in.providerCode() + ":";
        for (Overcharge over : audit.overcharges()) {
            SettlementExceptionType type = over.weightBand() ? SettlementExceptionType.WEIGHT_BAND_DISPUTE
                    : SettlementExceptionType.FEE_OVERCHARGE;
            String key = over.weightBand()
                    ? "WEIGHT_BAND_DISPUTE:" + prefix + st.statementRef() + ":" + awbKey
                    : "FEE_OVERCHARGE:" + prefix + st.statementRef() + ":" + awbKey + ":" + over.feeType();
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("feeType", over.feeType().name());
            evidence.put("chargedMinor", over.charged());
            evidence.put("expectedMinor", over.expected());
            evidence.put("chargedVatMinor", over.chargedVat());
            evidence.put("expectedVatMinor", over.expectedVat());
            evidence.put("vatMinor", over.vatMinor());
            evidence.put("toleranceMinor", over.toleranceMinor());
            evidence.put("contractId", pricing.contractId().toString());
            evidence.put("contractProvider", pricing.partyCode());
            evidence.put("zone", zone);
            evidence.put("weightGrams", shipment.declaredWeightGrams());
            if (over.weightBand()) {
                evidence.put("declaredGrams", shipment.declaredWeightGrams());
                evidence.put("billedGrams", line.weightGrams());
                evidence.put("declaredBand", over.declaredBand());
                evidence.put("chargedBand", over.chargedBand());
            }
            evidence.put("summaryEn", over.feeType() + " charged " + over.charged() + " against " + over.expected()
                    + " under the " + pricing.partyCode() + " contract.");
            evidence.put("summaryAr", "رسوم " + over.feeType() + " المحصلة " + over.charged() + " والمتوقعة "
                    + over.expected() + ".");
            evidence.put("rows", rows(st, line));
            findings.add(new Finding(type, key, shipment.id(), awbNormalized, List.of(line.statementLineId()),
                    over.exposureMinor(), evidence));
            if (!types.contains(type)) {
                types.add(type);
            }
        }

        // 6.7 expected COD, SHORT_COLLECTION, STATUS_CONFLICT
        Long expectedCod = null;
        Long variance = null;
        if (shipment != null) {
            CodExpectation.Explanation explanation = CodExpectation.explain(shipment,
                    in.codChanges().getOrDefault(shipment.id(), List.of()),
                    in.shipmentLines().getOrDefault(shipment.id(), List.of()), line.status(), line.returnReason());
            expectedCod = explanation.expectedMinor();
            if (audit.expectedFeesMinor() != null) {
                variance = expectedCod - audit.expectedFeesMinor() - audit.expectedVatMinor() - line.netMinor();
            }
            boolean explainable = CodExpectation.FINAL.contains(shipment.status())
                    || "DELIVERED".equals(CodExpectation.impliedStatus(line.status()))
                    || !"FORWARD".equals(shipment.kind());
            long shortBy = expectedCod - line.codMinor();
            ContractTerms toleranceTerms = terms != null ? terms : terms(counterparty);
            if (explainable && shortBy > FeeSchedule.tolerance(toleranceTerms, expectedCod)) {
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("baseMinor", explanation.baseMinor());
                evidence.put("codChanges", in.codChanges().getOrDefault(shipment.id(), List.of()).stream()
                        .map(c -> Map.of("seq", c.seq(), "oldMinor", c.oldMinor(), "newMinor", c.newMinor(),
                                "beforeOutForDelivery", c.beforeOutForDelivery()))
                        .toList());
                evidence.put("partialReductionMinor", explanation.reductionMinor());
                evidence.put("status", explanation.status());
                evidence.put("returnReason", explanation.returnReason());
                evidence.put("expectedMinor", expectedCod);
                evidence.put("collectedMinor", line.codMinor());
                evidence.put("deliveredOn", shipment.deliveredOn() == null ? null : shipment.deliveredOn().toString());
                evidence.put("summaryEn", "Collected " + line.codMinor() + " against an expected COD of " + expectedCod
                        + "; no COD change before out-for-delivery explains the difference.");
                evidence.put("summaryAr", "المحصل " + line.codMinor() + " والمتوقع " + expectedCod + ".");
                evidence.put("rows", rows(st, line));
                findings.add(new Finding(SettlementExceptionType.SHORT_COLLECTION,
                        "SHORT_COLLECTION:" + prefix + awbKey, shipment.id(), awbNormalized,
                        List.of(line.statementLineId()), shortBy, evidence));
                types.add(SettlementExceptionType.SHORT_COLLECTION);
            }
            if (CodExpectation.conflicts(line.status(), shipment.status())) {
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("statementStatus", line.status());
                evidence.put("shipmentStatus", shipment.status());
                evidence.put("eventDate", line.eventDate() == null ? null : line.eventDate().toString());
                evidence.put("summaryEn", "The statement says " + line.status() + " but the courier feed says "
                        + shipment.status() + ".");
                evidence.put("summaryAr", "حالة الكشف " + line.status() + " وحالة التتبع " + shipment.status() + ".");
                evidence.put("rows", rows(st, line));
                findings.add(new Finding(SettlementExceptionType.STATUS_CONFLICT,
                        "STATUS_CONFLICT:" + prefix + awbKey, shipment.id(), awbNormalized,
                        List.of(line.statementLineId()), variance == null ? 0 : Math.max(0, variance), evidence));
                types.add(SettlementExceptionType.STATUS_CONFLICT);
            }
        }

        // 6.8 duplicates and unknown shipments
        if (awbNormalized != null) {
            Map<FeeType, UUID> seen = chargedInStatement.computeIfAbsent(awbNormalized, k -> new HashMap<>());
            boolean duplicate = false;
            for (Map.Entry<FeeType, Long> fee : line.fees().entrySet()) {
                if (fee.getValue() <= 0) {
                    continue;
                }
                UUID first = seen.putIfAbsent(fee.getKey(), line.statementLineId());
                PriorLine earlier = null;
                for (PriorLine p : prior.getOrDefault(awbNormalized, List.of())) {
                    if (p.chargedFees().getOrDefault(fee.getKey(), 0L) > 0) {
                        earlier = p;
                        break;
                    }
                }
                if (first != null || earlier != null) {
                    long vat = audit.chargedVat(fee.getKey());
                    Map<String, Object> evidence = new LinkedHashMap<>();
                    evidence.put("component", fee.getKey().name());
                    evidence.put("feeType", fee.getKey().name());
                    evidence.put("amountMinor", fee.getValue());
                    evidence.put("vatMinor", vat);
                    evidence.put("otherStatementLineId", first != null ? first.toString() : null);
                    evidence.put("otherStatementId", earlier != null ? earlier.statementId().toString()
                            : st.id().toString());
                    evidence.put("otherStatementKey", earlier != null ? earlier.statementKey() : st.statementKey());
                    evidence.put("summaryEn", fee.getKey() + " charged twice for " + awbNormalized + ".");
                    evidence.put("summaryAr", "رسوم " + fee.getKey() + " محصلة مرتين للبوليصة " + awbNormalized + ".");
                    evidence.put("rows", rows(st, line));
                    findings.add(new Finding(SettlementExceptionType.DUPLICATE_CHARGE,
                            "DUPLICATE_CHARGE:" + prefix + st.statementRef() + ":" + awbNormalized + ":" + fee.getKey(),
                            shipment == null ? null : shipment.id(), awbNormalized, List.of(line.statementLineId()),
                            fee.getValue() + vat, evidence));
                    duplicate = true;
                }
            }
            if (line.codMinor() > 0) {
                for (PriorLine p : prior.getOrDefault(awbNormalized, List.of())) {
                    if (p.codMinor() > 0) {
                        Map<String, Object> evidence = new LinkedHashMap<>();
                        evidence.put("component", "COD");
                        evidence.put("amountMinor", line.codMinor());
                        evidence.put("otherStatementId", p.statementId().toString());
                        evidence.put("otherStatementKey", p.statementKey());
                        evidence.put("otherSettlementLineId", p.id().toString());
                        evidence.put("summaryEn", "The COD of " + awbNormalized + " is credited a second time.");
                        evidence.put("summaryAr", "مبلغ التحصيل للبوليصة " + awbNormalized + " مضاف مرة ثانية.");
                        evidence.put("rows", rows(st, line));
                        findings.add(new Finding(SettlementExceptionType.DUPLICATE_CHARGE,
                                "DUPLICATE_CHARGE:" + prefix + st.statementRef() + ":" + awbNormalized + ":COD",
                                shipment == null ? null : shipment.id(), awbNormalized,
                                List.of(line.statementLineId()), 0, evidence));
                        duplicate = true;
                        break;
                    }
                }
            }
            if (duplicate) {
                types.add(SettlementExceptionType.DUPLICATE_CHARGE);
            }
        }
        if (method == MatchMethod.NONE) {
            Shipment other = normalized != null ? normalized : exact;
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("orderNumber", line.orderNumber());
            evidence.put("otherProviderShipmentId", other == null ? null : other.id().toString());
            evidence.put("codMinor", line.codMinor());
            evidence.put("summaryEn", "No shipment of " + in.providerCode() + " matches "
                    + (line.awb() != null ? line.awb() : "order " + line.orderNumber()) + ".");
            evidence.put("summaryAr", "لا توجد شحنة مطابقة للسطر " + line.lineNo() + ".");
            evidence.put("rows", rows(st, line));
            findings.add(new Finding(SettlementExceptionType.UNKNOWN_SHIPMENT,
                    "UNKNOWN_SHIPMENT:" + prefix + st.statementRef() + ":" + awbKey, null, awbNormalized,
                    List.of(line.statementLineId()), audit.chargedFeesMinor() + audit.chargedVatMinor(), evidence));
            types.add(SettlementExceptionType.UNKNOWN_SHIPMENT);
        }

        // 6.10 lag sample
        LocalDate deliveredOn = shipment == null ? null : shipment.deliveredOn();
        Integer lag = null;
        if (deliveredOn != null && line.codMinor() > 0) {
            lag = awbNormalized == null ? null : in.predecessorLags().get(awbNormalized);
            if (lag == null) {
                UUID calendar = counterparty == null ? null : counterparty.calendarId();
                lag = Math.max(0, in.businessDays().between(calendar, deliveredOn, st.statementDate()));
            }
        }
        return new Settled(line, method, shipment, awbNormalized, carrier, pricing == null ? null : pricing.contractId(),
                audit.fees(), audit.chargedFeesMinor(), audit.expectedFeesMinor(), audit.chargedVatMinor(),
                audit.expectedVatMinor(), expectedCod, variance, List.copyOf(types), deliveredOn, lag);
    }

    /** The status expectations use: the feed's when final (commerce is the record of status), else the statement's. */
    static String expectationStatus(Shipment shipment, Line line) {
        if (CodExpectation.FINAL.contains(shipment.status())) {
            return shipment.status();
        }
        return CodExpectation.impliedStatus(line.status());
    }

    /**
     * Order-number match (6.3.3): shipments of the provider whose order digits equal the line's, without a current
     * line on another statement; among several, the one whose kind fits the printed status. Null unless exactly one.
     */
    private static Shipment byOrderNumber(Inputs in, Line line) {
        List<Shipment> candidates = new ArrayList<>();
        for (Shipment s : in.shipments()) {
            if (in.statement().counterpartyId().equals(s.providerPartyId()) && line.orderDigits().equals(s.orderDigits())
                    && !in.shipmentsInOtherChains().contains(s.id())) {
                candidates.add(s);
            }
        }
        if (candidates.size() > 1 && line.status() != null) {
            String kind = switch (line.status()) {
                case "EXCHANGE", "RETURN_PICKUP", "CASH_COLLECTION" -> line.status();
                default -> "FORWARD";
            };
            candidates.removeIf(s -> !kind.equals(s.kind()));
        }
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    /** The statement row cited as evidence. */
    private static List<Map<String, Object>> rows(Statement st, Line line) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("awb", line.awb());
        fields.put("orderNumber", line.orderNumber());
        fields.put("status", line.status());
        fields.put("codMinor", line.codMinor());
        line.fees().forEach((type, amount) -> fields.put(type.name(), amount));
        fields.put("vatMinor", line.vatMinor());
        fields.put("netMinor", line.netMinor());
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("source", "STATEMENT_LINE");
        row.put("reference", st.statementRef() + "#" + line.lineNo());
        row.put("fields", fields);
        return List.of(row);
    }

    private static ContractTerms terms(Pricing pricing) {
        return pricing == null ? null : pricing.terms();
    }

    /** Digits of an order number or reference, Arabic-Indic and Eastern Arabic digits as ASCII; null when none. */
    static String digits(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(cp -> {
            if (cp >= '0' && cp <= '9') {
                out.append((char) cp);
            } else if (cp >= 0x0660 && cp <= 0x0669) {
                out.append((char) ('0' + cp - 0x0660));
            } else if (cp >= 0x06F0 && cp <= 0x06F9) {
                out.append((char) ('0' + cp - 0x06F0));
            }
        });
        if (out.isEmpty()) {
            return null;
        }

        String value = out.toString();
        return value;
    }
}
