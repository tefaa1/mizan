package app.mizan.settlement.internal;

import static app.mizan.settlement.internal.WorldFixture.id;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.settlement.FeeType;
import app.mizan.settlement.MatchMethod;
import app.mizan.settlement.RemittanceVerified;
import app.mizan.settlement.SettlementExceptionType;
import app.mizan.settlement.StatementRevised;
import app.mizan.settlement.internal.EventAssembler.Posted;
import app.mizan.settlement.internal.Model.Line;
import app.mizan.settlement.internal.Model.PredecessorLine;
import app.mizan.settlement.internal.Model.PriorLine;
import app.mizan.settlement.internal.Model.Shipment;
import app.mizan.settlement.internal.Model.Statement;
import app.mizan.settlement.internal.StatementSettler.Finding;
import app.mizan.settlement.internal.StatementSettler.Inputs;
import app.mizan.settlement.internal.StatementSettler.Result;
import app.mizan.settlement.internal.StatementSettler.Settled;
import app.mizan.seed.generator.EgCalendar;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Every generated statement the R1 seed and tour upload (Swift October and its re-issue, Nile November incl. the hard
 * layout, ShipHub weekly) runs through matching, the fee audit and the COD check in statement-date order, with the
 * generator's shipments as commerce shows them. Exactly the planted cases of labels.json are flagged, the legitimate
 * variants raise nothing, every statement foots, and every event payload balances (COD = net + fees + VAT).
 */
class GeneratedStatementsSettlementTest {

    static GeneratedWorld world;
    static Map<String, Result> results = new LinkedHashMap<>();
    static Map<String, Object> events = new LinkedHashMap<>();
    static List<Finding> findings = new ArrayList<>();

    @BeforeAll
    static void settleTheWorld() {
        world = WorldFixture.world();
        Map<String, GeneratedWorld.Shipment> shipments = new HashMap<>();
        world.shipments().forEach(s -> shipments.put(s.awb(), s));
        Set<String> openItems = new HashSet<>();
        world.goLive().pendingCod().forEach(p -> openItems.add(p.openItemKey()));
        List<GeneratedWorld.ProviderStatement> statements = world.statements().stream()
                .filter(s -> !"HISTORY".equals(s.role()))
                .sorted(Comparator.comparing(GeneratedWorld.ProviderStatement::statementDate)
                        .thenComparing(GeneratedWorld.ProviderStatement::revision))
                .toList();
        // what earlier statements left current, as the store would show it
        List<PriorLine> current = new ArrayList<>();
        Map<String, List<PredecessorLine>> posted = new HashMap<>();
        for (GeneratedWorld.ProviderStatement gs : statements) {
            Statement st = WorldFixture.statement(gs, gs.netMinor());
            List<Line> lines = WorldFixture.lines(gs);
            List<Shipment> named = new ArrayList<>();
            Map<UUID, List<Model.CodChange>> changes = new HashMap<>();
            Map<UUID, List<Model.ShipmentLine>> shipmentLines = new HashMap<>();
            for (GeneratedWorld.StatementLine l : gs.lines()) {
                GeneratedWorld.Shipment s = shipments.get(l.awb());
                if (s != null) {
                    Shipment model = WorldFixture.shipment(s);
                    named.add(model);
                    changes.put(model.id(), WorldFixture.codChanges(s));
                    shipmentLines.put(model.id(), WorldFixture.shipmentLines(s));
                }
            }
            List<PriorLine> prior = current.stream().filter(p -> !p.statementKey().equals(gs.statementKey())).toList();
            List<PredecessorLine> predecessorLines = st.supersedesStatementId() == null ? List.of()
                    : posted.getOrDefault(gs.statementKey(), List.of());
            Map<String, Integer> lags = new HashMap<>();
            predecessorLines.forEach(p -> {
                if (p.remitLagBd() != null) {
                    lags.put(p.awbNormalized(), p.remitLagBd());
                }
            });
            Inputs inputs = new Inputs(st, gs.providerCode(), "SHIPHUB".equals(gs.providerCode()), lines, named,
                    changes, shipmentLines, openItems, WorldFixture.partyIds(), WorldFixture.contracts(), prior,
                    Set.of(), lags, (calendar, from, to) -> EgCalendar.INSTANCE.businessDaysBetween(from, to));
            Result result = StatementSettler.settle(inputs);
            String key = gs.statementKey() + "#" + gs.revision();
            results.put(key, result);
            findings.addAll(result.findings());
            if (predecessorLines.isEmpty()) {
                events.put(key, EventAssembler.remittance(st, gs.providerCode(), result.lines()));
            } else {
                Statement previous = WorldFixture.statement(
                        world.statement(gs.providerCode(), gs.statementRef(), gs.revision() - 1), null);
                Posted before = EventAssembler.posted(predecessorLines, List.of());
                events.put(key, EventAssembler.revision(st, gs.providerCode(), previous.id(), false, before,
                        EventAssembler.posted(result.lines()), previous.statementDate()));
                current.removeIf(p -> p.statementKey().equals(gs.statementKey()));
            }
            List<PredecessorLine> mine = new ArrayList<>();
            for (Settled s : result.lines()) {
                Map<FeeType, long[]> fees = new EnumMap<>(FeeType.class);
                Map<FeeType, Long> charged = new EnumMap<>(FeeType.class);
                s.fees().forEach((type, check) -> {
                    if (check.charged() != 0 || check.chargedVat() != 0) {
                        fees.put(type, new long[] {check.charged(), check.chargedVat()});
                        charged.put(type, check.charged());
                    }
                });
                mine.add(new PredecessorLine(UUID.randomUUID(), s.line().lineNo(), s.line().role(), "POSTED",
                        s.shipment() == null ? null : s.shipment().id(), s.line().awb(), s.awbNormalized(),
                        s.line().codMinor(), fees, s.line().netMinor(), s.deliveredOn(), s.remitLagBd()));
                current.add(new PriorLine(UUID.randomUUID(), st.id(), gs.statementKey(), s.awbNormalized(),
                        s.line().codMinor(), charged));
            }
            posted.put(gs.statementKey(), mine);
        }
    }

    @Test
    void theSeedAndTourStatementsAreAllSettled() {
        assertThat(results).containsKeys("SWIFT:SWF-2026-10#1", "SWIFT:SWF-2026-10#2", "NILE:NE-20261126#1",
                "NILE:NE-20261104#1", "SHIPHUB:SH-20261101#1", "SHIPHUB:SH-20261122#1");
        assertThat(results).hasSize(2 + 8 + 4);
        results.forEach((key, result) -> assertThat(result.foots()).as(key + " foots").isTrue());
    }

    @Test
    void exactlyThePlantedExceptionsAreFlaggedWithTheirExposure() {
        Set<SettlementExceptionType> settlementTypes = Set.of(SettlementExceptionType.values());
        Map<String, Long> expected = new java.util.TreeMap<>();
        for (GeneratedWorld.PlantedCase planted : world.planted()) {
            if (!"EXCEPTION".equals(planted.category()) || planted.exceptionType() == null
                    || settlementTypes.stream().noneMatch(t -> t.name().equals(planted.exceptionType()))) {
                continue;
            }
            expected.put(planted.exceptionType() + "|" + planted.facts().get("evidenceKey"),
                    ((Number) planted.facts().get("exposureMinor")).longValue());
        }
        Map<String, Long> flagged = new java.util.TreeMap<>();
        findings.forEach(f -> flagged.put(f.type() + "|" + f.evidenceKey(), f.exposureMinor()));

        assertThat(flagged).isEqualTo(expected);
        assertThat(expected).containsOnlyKeys(
                "FEE_OVERCHARGE|FEE_OVERCHARGE:NILE:NE-20261104:NE7204107783:DELIVERY",
                "SHORT_COLLECTION|SHORT_COLLECTION:NILE:NE7204109141",
                "FEE_OVERCHARGE|FEE_OVERCHARGE:NILE:NE-20261126:NE7204109327:DELIVERY",
                "FEE_OVERCHARGE|FEE_OVERCHARGE:NILE:NE-20261126:NE7204109167:COD_COLLECTION");
        assertThat(expected).containsEntry("FEE_OVERCHARGE|FEE_OVERCHARGE:NILE:NE-20261104:NE7204107783:DELIVERY",
                1710L);
        assertThat(expected).containsEntry("SHORT_COLLECTION|SHORT_COLLECTION:NILE:NE7204109141", 20000L);
        assertThat(expected).containsEntry("FEE_OVERCHARGE|FEE_OVERCHARGE:NILE:NE-20261126:NE7204109327:DELIVERY",
                2850L);
        assertThat(expected).containsEntry("FEE_OVERCHARGE|FEE_OVERCHARGE:NILE:NE-20261126:NE7204109167:COD_COLLECTION",
                837L + 117L);
    }

    @Test
    void theHardLayoutStatementFlagsTwoOverchargesAndOneShortCollection() {
        Result nile = results.get("NILE:NE-20261126#1");
        Map<SettlementExceptionType, Long> byType = nile.findings().stream()
                .collect(Collectors.groupingBy(Finding::type, () -> new EnumMap<>(SettlementExceptionType.class),
                        Collectors.counting()));
        assertThat(byType).containsOnly(Map.entry(SettlementExceptionType.FEE_OVERCHARGE, 2L),
                Map.entry(SettlementExceptionType.SHORT_COLLECTION, 1L));
        // the overcharged lines show the expected and the charged amounts
        Settled delivery = line(nile, "NE7204109327");
        assertThat(delivery.fees().get(FeeType.DELIVERY).charged()).isEqualTo(6500);
        assertThat(delivery.fees().get(FeeType.DELIVERY).expected()).isEqualTo(4000);
        Settled codFee = line(nile, "NE7204109167");
        assertThat(codFee.fees().get(FeeType.COD_COLLECTION).charged()).isEqualTo(1674);
        assertThat(codFee.fees().get(FeeType.COD_COLLECTION).expected()).isEqualTo(837);
        assertThat(codFee.fees().get(FeeType.COD_COLLECTION).chargedVat()).isEqualTo(234);
        assertThat(codFee.fees().get(FeeType.COD_COLLECTION).expectedVat()).isEqualTo(117);
        // the hard layout prints order numbers in Arabic-Indic digits; AWBs still match first
        assertThat(nile.lines()).allSatisfy(l -> assertThat(l.method()).isEqualTo(MatchMethod.EXACT_AWB));
    }

    @Test
    void theLegitimateVariantsRaiseNothing() {
        Set<String> flaggedAwbs = new TreeSet<>();
        findings.forEach(f -> flaggedAwbs.add(f.awb()));
        List<String> legit = world.planted().stream().filter(p -> "NO_EXCEPTION".equals(p.category()))
                .map(GeneratedWorld.PlantedCase::awb).toList();
        assertThat(legit).contains("NE7204109229", "NE7204109219", "NE7204109289", "NE7204107825", "LT513202651",
                "NE7204107999", "CP880418553", "NE7204108120");
        assertThat(flaggedAwbs).doesNotContainAnyElementsOf(legit);
        Result nile = results.get("NILE:NE-20261126#1");
        assertThat(line(nile, "NE7204109219").expectedCodMinor()).isEqualTo(72800);
        assertThat(line(nile, "NE7204109229").expectedCodMinor()).isEqualTo(73700);
        assertThat(line(nile, "NE7204109289").expectedCodMinor()).isEqualTo(5000);
        assertThat(line(nile, "NE7204109141").expectedCodMinor()).isEqualTo(109700);
    }

    @Test
    void swiftOctoberMatchesEveryLineToAShipmentAndRaisesNoUnknownShipment() {
        for (String key : List.of("SWIFT:SWF-2026-10#1", "SWIFT:SWF-2026-10#2")) {
            Result swift = results.get(key);
            assertThat(swift.findings()).as(key).isEmpty();
            assertThat(swift.lines()).as(key).allSatisfy(l -> {
                assertThat(l.shipment()).isNotNull();
                assertThat(l.contractId()).isEqualTo(id("contract|SWIFT"));
                assertThat(l.expectedFeesMinor()).isNotNull();
            });
        }
        assertThat(results.get("SWIFT:SWF-2026-10#1").lines()).hasSize(172);
        assertThat(results.get("SWIFT:SWF-2026-10#2").lines()).hasSize(173);
    }

    @Test
    void shipHubLinesArePricedWithTheNamedCarriersContract() {
        Result w2 = results.get("SHIPHUB:SH-20261108#1");
        assertThat(w2.lines()).allSatisfy(l -> {
            assertThat(l.carrierPartyId()).isIn(id("LOTUS"), id("CANAL"));
            assertThat(l.contractId()).isIn(id("contract|LOTUS"), id("contract|CANAL"));
            assertThat(l.fees().get(FeeType.OTHER).expected()).isEqualTo(500);
            assertThat(l.varianceMinor()).isZero();
        });
    }

    @Test
    void everyEventBalancesAndRemittancesCarryThePrintedNet() {
        for (GeneratedWorld.ProviderStatement gs : world.statements()) {
            String key = gs.statementKey() + "#" + gs.revision();
            Object event = events.get(key);
            if (event instanceof RemittanceVerified rv) {
                long cod = rv.lines().stream().mapToLong(RemittanceVerified.Line::codMinor).sum();
                long fees = rv.lines().stream().flatMap(l -> l.fees().stream())
                        .mapToLong(RemittanceVerified.Fee::netMinor).sum();
                long vat = rv.lines().stream().flatMap(l -> l.fees().stream())
                        .mapToLong(RemittanceVerified.Fee::vatMinor).sum();
                assertThat(rv.netMinor()).as(key).isEqualTo(gs.netMinor());
                assertThat(cod).as(key + ": COD = net + fees + VAT").isEqualTo(rv.netMinor() + fees + vat);
                assertThat(fees).as(key).isEqualTo(gs.feesNetMinor());
                assertThat(vat).as(key).isEqualTo(gs.vatMinor());
                assertThat(rv.adjustments()).as(key).isEmpty();
                assertThat(rv.lines()).allSatisfy(l -> assertThat(l.awb()).matches("[A-Z0-9]+"));
            }
        }
        assertThat(events.values()).filteredOn(RemittanceVerified.class::isInstance).hasSize(13);
    }

    @Test
    void swiftsReissuePostsOnlyTheFourChangedAwbs() {
        StatementRevised revised = (StatementRevised) events.get("SWIFT:SWF-2026-10#2");
        assertThat(revised.netDeltaMinor()).isEqualTo(39_008);
        assertThat(revised.banked()).isFalse();
        assertThat(revised.supersedesStatementId()).isEqualTo(id("SWIFT:SWF-2026-10#1"));
        assertThat(revised.lines()).extracting(RemittanceVerified.Line::awb)
                .containsExactlyInAnyOrder("SW40320210", "SW40320276", "SW40319960", "SW40320533");
        RemittanceVerified.Line typo = revised.lines().stream().filter(l -> l.awb().equals("SW40319960")).findFirst()
                .orElseThrow();
        assertThat(typo.codMinor()).isEqualTo(58800 - 85800);
        assertThat(revised.adjustments()).isEmpty();
        // the re-issue keeps the first remittance's lag samples
        Result rev1 = results.get("SWIFT:SWF-2026-10#1");
        Result rev2 = results.get("SWIFT:SWF-2026-10#2");
        Settled first = line(rev1, "SW40319960");
        assertThat(line(rev2, "SW40319960").remitLagBd()).isEqualTo(first.remitLagBd()).isNotNull();
    }

    static Settled line(Result result, String awb) {
        return result.lines().stream().filter(l -> awb.equals(l.awbNormalized())).findFirst().orElseThrow();
    }
}
