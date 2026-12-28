package app.mizan.seed.generator;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.seed.generator.GeneratedWorld.ClaimResponseLine;
import app.mizan.seed.generator.GeneratedWorld.PlantedCase;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.Shipment;
import app.mizan.seed.generator.GeneratedWorld.StatementLine;
import app.mizan.seed.generator.GeneratorFixtures.Line;
import app.mizan.seed.generator.GeneratorFixtures.Parsed;
import app.mizan.seed.generator.GeneratorFixtures.Rendered;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Ground truth of the planted cases against the generated world and the rendered files. */
class PlantedCasesTest {

    private static final LocalDate BUSINESS_DATE = GeneratorConfig.BUSINESS_DATE;
    private final EgCalendar cal = EgCalendar.INSTANCE;

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void exactlyTheThreeDnrSwiftParcelsAreOlderThanLagPlusGrace(boolean heldOut) {
        GeneratedWorld w = GeneratorFixtures.get(heldOut).world();
        Contract swift = Contract.load("SWIFT");
        int threshold = swift.expectedLagBd() + swift.graceBd();
        Set<String> onStatements = new HashSet<>();
        for (ProviderStatement s : w.statements()) {
            if (s.providerCode().equals("SWIFT") && !(s.statementRef().equals("SWF-2026-10") && s.revision() == 1)) {
                s.lines().forEach(l -> onStatements.add(l.awb()));
            }
        }
        List<Shipment> unremitted = w.shipments().stream()
                .filter(s -> s.providerCode().equals("SWIFT") && s.collectedCodMinor() > 0)
                .filter(s -> !onStatements.contains(s.awb())).toList();
        Set<String> overdue = unremitted.stream()
                .filter(s -> cal.businessDaysBetween(s.finalOn(), BUSINESS_DATE) > threshold)
                .map(Shipment::awb).collect(Collectors.toSet());
        Set<String> dnr = w.planted().stream()
                .filter(p -> p.category().equals("EXCEPTION") && "DELIVERED_NOT_REMITTED".equals(p.exceptionType()))
                .map(PlantedCase::awb).collect(Collectors.toSet());
        assertThat(overdue).hasSize(3).isEqualTo(dnr);
        for (String awb : dnr) {
            LocalDate delivered = w.shipment(awb).finalOn();
            assertThat(delivered).isBetween(LocalDate.of(2026, 10, 4), LocalDate.of(2026, 10, 8));
            assertThat(w.goLive().pendingCod()).anyMatch(p -> p.awb().equals(awb));
        }
        // every other open Swift parcel is younger than the contract threshold, also after the rev2 addition
        assertThat(unremitted).filteredOn(s -> !dnr.contains(s.awb()))
                .allMatch(s -> cal.businessDaysBetween(s.finalOn(), BUSINESS_DATE) <= 24);
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void theExpiringNileOverchargeIsDueOneToFiveBusinessDaysAfterTheBusinessDate(boolean heldOut) {
        GeneratedWorld w = GeneratorFixtures.get(heldOut).world();
        PlantedCase p = w.planted("NILE_EXPIRING_FEE_OVERCHARGE");
        ProviderStatement st = w.statements().stream().filter(s -> s.statementRef().equals(p.statementRef()))
                .findFirst().orElseThrow();
        assertThat(st.role()).isEqualTo("SEED_UPLOAD");
        assertThat(st.periodEnd()).isBefore(LocalDate.of(2026, 11, 26));
        StatementLine line = st.lines().stream().filter(l -> l.awb().equals(p.awb())).findFirst().orElseThrow();
        assertThat(line.fee("DELIVERY")).isEqualTo(5500);
        assertThat(Contract.load("NILE").deliveryFee(line.zone(), line.weightGrams())).isEqualTo(4000);
        int window = Contract.load("NILE").claimWindowsBd().get("FEE_OVERCHARGE");
        for (LocalDate trigger : List.of(st.statementDate(), line.eventDate())) {
            LocalDate deadline = cal.addBusinessDays(trigger, window);
            assertThat(cal.businessDaysBetween(BUSINESS_DATE, deadline)).as("deadline " + deadline).isBetween(1, 5);
            assertThat(deadline).isBefore(cal.addBusinessDays(BUSINESS_DATE, 10));
        }
        assertThat(p.facts()).containsEntry("overchargeMinor", 1500L).containsEntry("exposureMinor", 1710L)
                .containsEntry("expiredAfterAdvance", true);
        // no other exception planted on the S8 file expires within 10 business days
        assertThat(w.planted()).filteredOn(c -> "NE-20261126".equals(c.statementRef())
                        && c.category().equals("EXCEPTION"))
                .hasSize(3)
                .allMatch(c -> cal.businessDaysBetween(BUSINESS_DATE,
                        LocalDate.parse(c.facts().get("deadlineFromStatementDate").toString())) > 10);
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void theNewLayoutStatementCarriesItsPlantedCases(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        GeneratedWorld w = r.world();
        Parsed s8 = GeneratorFixtures.nileV2(r.files().get("nile-statement-2026-11-26.xlsx"));
        PlantedCase shortCase = w.planted("NILE_S8_SHORT_COLLECTION");
        Shipment shortShip = w.shipment(shortCase.awb());
        Line shortLine = line(s8, shortCase.awb());
        assertThat(shortShip.expectedCodMinor() - shortLine.codMinor()).isEqualTo(20_000);
        assertThat(shortShip.codChanges()).singleElement().satisfies(c -> {
            assertThat(c.beforeOutForDelivery()).isFalse();
            assertThat(c.changedAt()).isAfter(shortShip.outForDeliveryAt()).isBefore(shortShip.finalAt());
        });

        Shipment legit = w.shipment(w.planted("NILE_S8_LEGIT_COD_EDIT").awb());
        assertThat(legit.codChanges()).singleElement().satisfies(c -> {
            assertThat(c.beforeOutForDelivery()).isTrue();
            assertThat(c.changedAt()).isBefore(legit.outForDeliveryAt());
        });
        assertThat(line(s8, legit.awb()).codMinor()).isEqualTo(legit.expectedCodMinor())
                .isLessThan(legit.initialCodMinor());

        Shipment partial = w.shipment(w.planted("NILE_S8_PARTIAL_DELIVERY").awb());
        assertThat(partial.lines()).hasSize(3);
        assertThat(partial.lines().stream().filter(l -> l.deliveredQty() == l.qty())).hasSize(2);
        long shipping = w.orders().stream().filter(o -> o.id() == partial.orderId()).findFirst().orElseThrow()
                .shippingMinor();
        assertThat(line(s8, partial.awb()).codMinor()).isEqualTo(shipping
                + partial.lines().stream().mapToLong(GeneratedWorld.ShipmentLine::deliveredGrossMinor).sum());
        assertThat(line(s8, partial.awb()).status()).isEqualTo("تسليم جزئي");

        Line refusal = line(s8, w.planted("NILE_S8_REFUSAL_FEE").awb());
        assertThat(refusal.codMinor()).isEqualTo(5000);
        assertThat(refusal.status()).isEqualTo("رفض الاستلام");
        assertThat(refusal.netMinor()).isNegative();

        assertThat(line(s8, w.planted("NILE_S8_FEE_OVERCHARGE_DELIVERY").awb()).fees().get("DELIVERY"))
                .isEqualTo(6500);
        Line codOver = line(s8, w.planted("NILE_S8_FEE_OVERCHARGE_COD").awb());
        assertThat(codOver.fees().get("COD_COLLECTION")).isEqualTo(2 * Contract.load("NILE").codFee(codOver.codMinor()));

        // the short is the only unexplained COD difference among November's delivered forward parcels
        List<String> unexplained = w.shipments().stream()
                .filter(s -> !s.referenceOnly() && s.kind().equals("FORWARD") && s.status().equals("DELIVERED"))
                .filter(s -> s.collectedCodMinor() != s.expectedCodMinor()).map(Shipment::awb).toList();
        assertThat(unexplained).containsExactly(shortCase.awb());
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void claimResponseAcceptsTwoAndRejectsTheCappedOne(boolean heldOut) {
        Rendered r = GeneratorFixtures.get(heldOut);
        List<CSVRecord> rows = GeneratorFixtures.csv(r.files().get(WorldFiles.CLAIM_RESPONSE));
        assertThat(rows.get(0).values()).containsExactlyElementsOf(StatementWriters.CLAIM_RESPONSE_HEADER);
        assertThat(rows.get(rows.size() - 1).get(0)).isEqualTo("TOTAL");
        List<ClaimResponseLine> lines = r.world().claimResponse();
        assertThat(lines).hasSize(3);
        assertThat(lines).filteredOn(c -> c.decision().equals("ACCEPTED")).hasSize(2)
                .allMatch(c -> c.acceptedMinor() == r.world().shipment(c.awb()).collectedCodMinor()
                        && c.claimedMinor() == c.acceptedMinor());
        assertThat(lines).filteredOn(c -> c.decision().equals("REJECTED")).singleElement().satisfies(c -> {
            assertThat(c.reasonCode()).isEqualTo("RTS-CONFIRMED");
            assertThat(c.acceptedMinor()).isZero();
            assertThat(r.world().shipment(c.awb()).collectedCodMinor()).isGreaterThan(200_000);
            assertThat(c.claimedMinor()).isEqualTo(200_000);
        });
    }

    @ParameterizedTest(name = "heldOut={0}")
    @ValueSource(booleans = {false, true})
    void labelsCoverEveryPlantedCase(boolean heldOut) {
        GeneratedWorld w = GeneratorFixtures.get(heldOut).world();
        assertThat(w.planted()).filteredOn(p -> p.category().equals("EXCEPTION")).hasSize(7);
        assertThat(w.planted()).filteredOn(p -> p.category().equals("NO_EXCEPTION")).hasSize(8)
                .allSatisfy(p -> assertThat(p.facts()).containsEntry("feesMatchContract", true));
        assertThat(w.planted()).filteredOn(p -> p.category().equals("BANK")).hasSize(15);
        assertThat(w.planted()).extracting(PlantedCase::id).doesNotHaveDuplicates();
        for (PlantedCase p : w.planted()) {
            if (p.awb() != null) {
                assertThat(w.shipment(p.awb())).isNotNull();
            }
            if (p.category().equals("EXCEPTION")) {
                assertThat(p.facts()).containsKey("evidenceKey").containsKey("exposureMinor");
            }
        }
        assertThat(w.planted()).extracting(PlantedCase::id).contains("NILE_EXCHANGE", "SHIPHUB_EXCHANGE",
                "NILE_RETURN_PICKUP", "SHIPHUB_RETURN_PICKUP", "NILE_CASH_COLLECTION", "SWIFT_OCT_REISSUE",
                "SWIFT_CLAIM_RESPONSE", "GO_LIVE_TIE_OUT", "NILE_S8_NEW_LAYOUT");
        assertThat(w.shipment(w.planted("SHIPHUB_EXCHANGE").awb()).carrierCode()).isEqualTo("LOTUS");
        assertThat(w.shipment(w.planted("SHIPHUB_RETURN_PICKUP").awb()).carrierCode()).isEqualTo("CANAL");
        assertThat(w.shipment(w.planted("NILE_RETURN_PICKUP").awb()).collectedCodMinor()).isNegative();
    }

    @Test
    void theHeldOutWorldMovesEveryPlantedCase() {
        GeneratedWorld demo = GeneratorFixtures.get(false).world();
        GeneratedWorld held = GeneratorFixtures.get(true).world();
        assertThat(held.config().effectiveSeed()).isNotEqualTo(demo.config().effectiveSeed());
        assertThat(held.planted("NILE_EXPIRING_FEE_OVERCHARGE").statementRef())
                .isNotEqualTo(demo.planted("NILE_EXPIRING_FEE_OVERCHARGE").statementRef());
        for (PlantedCase p : demo.planted()) {
            if (p.awb() != null && !p.category().equals("BANK")) {
                assertThat(held.planted(p.id()).awb()).as(p.id()).isNotEqualTo(p.awb());
            }
        }
        Set<LocalDate> demoDnrDays = demo.planted().stream().filter(p -> p.id().startsWith("SWIFT_DNR_"))
                .map(p -> demo.shipment(p.awb()).finalOn()).collect(Collectors.toSet());
        Set<LocalDate> heldDnrDays = held.planted().stream().filter(p -> p.id().startsWith("SWIFT_DNR_"))
                .map(p -> held.shipment(p.awb()).finalOn()).collect(Collectors.toSet());
        assertThat(heldDnrDays).isNotEqualTo(demoDnrDays);
    }

    private static Line line(Parsed p, String awb) {
        return p.lines().stream().filter(l -> l.awb().equals(awb)).findFirst().orElseThrow();
    }
}
