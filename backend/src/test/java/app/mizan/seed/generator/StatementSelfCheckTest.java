package app.mizan.seed.generator;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.seed.generator.GeneratedWorld.PendingCodItem;
import app.mizan.seed.generator.GeneratedWorld.PlantedCase;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.Shipment;
import app.mizan.seed.generator.GeneratorFixtures.Line;
import app.mizan.seed.generator.GeneratorFixtures.Parsed;
import app.mizan.seed.generator.GeneratorFixtures.Rendered;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** SPEC 6.4 self-checks on the rendered statement files (parsed back independently of the model). */
class StatementSelfCheckTest {

    private static Map<String, Parsed> parsedStatements(Rendered r) {
        Map<String, Parsed> out = new HashMap<>();
        for (ProviderStatement s : r.world().statements()) {
            out.put(s.fileName(), GeneratorFixtures.parse(s.layout(), r.files().get(s.fileName())));
        }
        return out;
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void everyStatementFootsAndEveryNetIsCodMinusFees(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        for (ProviderStatement s : r.world().statements()) {
            Parsed p = GeneratorFixtures.parse(s.layout(), r.files().get(s.fileName()));
            assertThat(p.ref()).as(s.fileName()).isEqualTo(s.statementRef());
            assertThat(p.lines()).as(s.fileName()).hasSize(s.lines().size()).isNotEmpty();
            assertThat(p.footer().count()).as(s.fileName()).isEqualTo(p.lines().size());
            assertThat(p.footer().codMinor()).as(s.fileName()).isEqualTo(p.sumCod());
            assertThat(p.footer().feesMinor()).as(s.fileName()).isEqualTo(p.sumFees());
            assertThat(p.footer().vatMinor()).as(s.fileName()).isEqualTo(p.sumVat());
            assertThat(p.footer().netMinor()).as(s.fileName()).isEqualTo(p.sumNet())
                    .isEqualTo(s.netMinor());
            for (Line l : p.lines()) {
                assertThat(l.netMinor()).as(s.fileName() + " " + l.awb())
                        .isEqualTo(l.codMinor() - l.feesMinor() - l.vatMinor());
            }
        }
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void everyNileAndShipHubAwbIsANovemberShipmentAndAppearsOnce(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        Map<String, Shipment> november = r.world().shipments().stream().filter(s -> !s.referenceOnly())
                .collect(Collectors.toMap(Shipment::awb, s -> s));
        Map<String, Integer> seen = new HashMap<>();
        for (ProviderStatement s : r.world().statements()) {
            if (s.providerCode().equals("SWIFT")) {
                continue;
            }
            for (Line l : GeneratorFixtures.parse(s.layout(), r.files().get(s.fileName())).lines()) {
                Shipment sh = november.get(l.awb());
                assertThat(sh).as(l.awb() + " on " + s.fileName()).isNotNull();
                assertThat(sh.providerCode()).isEqualTo(s.providerCode());
                assertThat(l.carrier()).isEqualTo(sh.carrierCode());
                assertThat(sh.finalOn()).isBetween(s.periodStart(), s.periodEnd());
                seen.merge(l.awb(), 1, Integer::sum);
            }
        }
        assertThat(seen.values()).allMatch(n -> n == 1);
        for (Shipment sh : november.values()) {
            boolean coveredPeriod = sh.providerCode().equals("NILE")
                    || sh.providerCode().equals("SHIPHUB") && sh.finalOn().getDayOfMonth() <= 28;
            if (coveredPeriod) {
                assertThat(seen).as("statement line for " + sh.awb()).containsKey(sh.awb());
            }
        }
        assertThat(november.values()).allMatch(s -> s.finalOn().getMonthValue() == 11);
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void onlyPlantedLinesDeviateFromTheContracts(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        FeeEngine engine = new FeeEngine(Contract.loadAll());
        Map<String, Shipment> byAwb = r.world().shipments().stream()
                .collect(Collectors.toMap(Shipment::awb, s -> s));
        Set<String> plantedOvercharges = r.world().planted().stream()
                .filter(p -> "FEE_OVERCHARGE".equals(p.exceptionType())).map(PlantedCase::awb)
                .collect(Collectors.toSet());
        Set<String> deviating = new HashSet<>();
        for (ProviderStatement s : r.world().statements()) {
            if (s.statementRef().equals("SWF-2026-10") && s.revision() == 1) {
                continue; // the first issue carries the corrected deviations (see the revision test)
            }
            for (Line l : GeneratorFixtures.parse(s.layout(), r.files().get(s.fileName())).lines()) {
                Shipment sh = byAwb.get(l.awb());
                Map<String, Long> expected = expectedFees(engine, sh);
                Map<String, Long> charged = new HashMap<>(l.fees());
                charged.values().removeIf(v -> v == 0);
                if (!charged.equals(expected)) {
                    deviating.add(l.awb());
                }
                long statementCod = sh.kind().equals("FORWARD") && sh.status().equals("RETURNED")
                        ? sh.refusalFeeMinor() : sh.collectedCodMinor();
                assertThat(l.codMinor()).as(l.awb()).isEqualTo(statementCod);
            }
        }
        assertThat(deviating).isEqualTo(plantedOvercharges).hasSize(3);
    }

    private static Map<String, Long> expectedFees(FeeEngine engine, Shipment s) {
        Contract c = engine.contract(s.carrierCode());
        long cod = s.kind().equals("FORWARD") && s.status().equals("RETURNED") ? s.refusalFeeMinor()
                : s.collectedCodMinor();
        Map<String, Long> fees = new HashMap<>();
        switch (s.kind()) {
            case "FORWARD" -> {
                fees.put("DELIVERY", c.deliveryFee(s.zone(), s.declaredWeightGrams()));
                fees.put("COD_COLLECTION", c.codFee(cod));
                if (s.status().equals("PARTIALLY_DELIVERED")
                        || s.status().equals("RETURNED") && "UNREACHABLE".equals(s.returnReason())) {
                    fees.put("RETURN", c.returnFeeMinor());
                }
                if (s.status().equals("RETURNED") && "REFUSED".equals(s.returnReason())) {
                    fees.put("REFUSAL", c.refusalMerchantMinor());
                }
            }
            case "EXCHANGE" -> {
                fees.put("DELIVERY", c.deliveryFee(s.zone(), s.declaredWeightGrams()));
                fees.put("COD_COLLECTION", c.codFee(cod));
                fees.put("RETURN", c.returnFeeMinor());
            }
            case "RETURN_PICKUP" -> fees.put("RETURN", c.returnFeeMinor());
            default -> {
                fees.put("DELIVERY", c.deliveryFee(s.zone(), s.declaredWeightGrams()));
                fees.put("COD_COLLECTION", c.codFee(cod));
            }
        }
        if (s.providerCode().equals("SHIPHUB")) {
            fees.put("OTHER", engine.contract("SHIPHUB").aggregatorFeeMinor());
        }
        fees.values().removeIf(v -> v == 0);
        return fees;
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void swiftOctoberStatementClearsOnlyPendingCodAwbsAndOmitsTheThreeDnr(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        GeneratedWorld w = r.world();
        Map<String, Long> pending = w.goLive().pendingCod().stream()
                .collect(Collectors.toMap(PendingCodItem::awb, PendingCodItem::codMinor));
        Set<String> backfilled = w.shipments().stream().filter(Shipment::referenceOnly)
                .filter(s -> s.finalOn().getMonthValue() == 10).map(Shipment::awb).collect(Collectors.toSet());
        List<String> dnr = w.planted().stream().filter(p -> "DELIVERED_NOT_REMITTED".equals(p.exceptionType())
                && p.category().equals("EXCEPTION")).map(PlantedCase::awb).toList();
        assertThat(dnr).hasSize(3);
        Set<String> cleared = new HashSet<>();
        for (int rev = 1; rev <= 2; rev++) {
            ProviderStatement s = w.statement("SWIFT", "SWF-2026-10", rev);
            for (Line l : GeneratorFixtures.swift(r.files().get(s.fileName())).lines()) {
                assertThat(backfilled).as("no UNKNOWN_SHIPMENT: " + l.awb()).contains(l.awb());
                assertThat(dnr).doesNotContain(l.awb());
                if (l.codMinor() > 0) {
                    assertThat(pending).as("pending COD for " + l.awb()).containsKey(l.awb());
                    if (rev == 2) {
                        assertThat(l.codMinor()).isEqualTo(pending.get(l.awb()));
                        cleared.add(l.awb());
                    }
                }
            }
        }
        Set<String> expectedOpen = new HashSet<>(pending.keySet());
        expectedOpen.removeAll(cleared);
        assertThat(expectedOpen).containsExactlyInAnyOrderElementsOf(dnr);
        assertThat(pending).hasSizeBetween(120, 190);
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void reissueDiffersExactlyAsSpecified(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        GeneratedWorld w = r.world();
        Map<String, Line> rev1 = new HashMap<>();
        for (Line l : GeneratorFixtures.swift(r.files().get(w.statement("SWIFT", "SWF-2026-10", 1).fileName()))
                .lines()) {
            rev1.put(l.awb(), l);
        }
        Map<String, Line> rev2 = new HashMap<>();
        for (Line l : GeneratorFixtures.swift(r.files().get(w.statement("SWIFT", "SWF-2026-10", 2).fileName()))
                .lines()) {
            rev2.put(l.awb(), l);
        }
        Set<String> added = new HashSet<>(rev2.keySet());
        added.removeAll(rev1.keySet());
        assertThat(rev1.keySet()).isSubsetOf(rev2.keySet());
        assertThat(added).hasSize(1);
        String addedAwb = added.iterator().next();
        assertThat(w.goLive().pendingCod()).anyMatch(p -> p.awb().equals(addedAwb));
        List<String> feeOnly = new ArrayList<>();
        List<String> amount = new ArrayList<>();
        for (Map.Entry<String, Line> e : rev1.entrySet()) {
            Line a = e.getValue();
            Line b = rev2.get(e.getKey());
            if (a.equals(b)) {
                continue;
            }
            if (a.codMinor() == b.codMinor()) {
                feeOnly.add(e.getKey());
                assertThat(a.fees().get("COD_COLLECTION")).isZero();
                assertThat(b.fees().get("COD_COLLECTION")).isPositive();
                assertThat(a.fees().get("DELIVERY")).isEqualTo(b.fees().get("DELIVERY"));
            } else {
                amount.add(e.getKey());
                assertThat(a.codMinor()).isGreaterThan(b.codMinor());
            }
        }
        assertThat(feeOnly).hasSize(2);
        assertThat(amount).hasSize(1);
        PlantedCase reissue = w.planted("SWIFT_OCT_REISSUE");
        assertThat(reissue.facts().get("rev2NetMinor"))
                .isEqualTo(GeneratorFixtures.swift(r.files().get("swift-statement-2026-10-rev2.csv")).footer()
                        .netMinor());
    }
}
