package app.mizan.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.settlement.RemittanceVerified.Adjustment;
import app.mizan.settlement.RemittanceVerified.AdjustmentKind;
import app.mizan.settlement.RemittanceVerified.Fee;
import app.mizan.settlement.RemittanceVerified.Line;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The business event payloads of SPEC 4.3: member names, event keys, and the balancing identity the ledger relies on,
 * checked with the R1 tour's Swift October re-issue (generator.md 7.1: rev2 - rev1 = 76,191.05 - 75,800.97 = 390.08).
 */
class SettlementEventsTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final UUID SWIFT = UUID.fromString("00000000-0000-0000-0005-000000000001");
    static final UUID REV1 = UUID.fromString("0193a5d0-0000-7000-8000-000000000001");
    static final UUID REV2 = UUID.fromString("0193a5d0-0000-7000-8000-000000000002");

    @Test
    void remittanceVerifiedCarriesTheSpecMembersAndBalances() {
        Line delivered = new Line("SW40320533", UUID.randomUUID(), 72_800,
                List.of(new Fee(FeeType.DELIVERY, 4_500, 630), new Fee(FeeType.COD_COLLECTION, 728, 102)));
        RemittanceVerified event = new RemittanceVerified(REV1, "SWIFT:SWF-2026-10", SWIFT, "SWIFT",
                LocalDate.of(2026, 11, 9), 66_840, List.of(delivered), List.of(), "EGP");

        JsonNode json = JSON.valueToTree(event);

        assertThat(names(json)).containsExactly("statementId", "statementKey", "providerPartyId", "providerCode",
                "statementDate", "netMinor", "lines", "adjustments", "currency");
        assertThat(names(json.get("lines").get(0))).containsExactly("awb", "shipmentId", "codMinor", "fees");
        assertThat(names(json.get("lines").get(0).get("fees").get(0))).containsExactly("feeType", "netMinor", "vatMinor");
        assertThat(json.get("statementDate").asString()).isEqualTo("2026-11-09");
        assertThat(JSON.treeToValue(json, RemittanceVerified.class)).isEqualTo(event);
        assertThat(RemittanceVerified.eventKey(REV1)).isEqualTo("RemittanceVerified:" + REV1);
    }

    @Test
    void aNetThatDoesNotBalanceIsRejected() {
        Line line = new Line("NE7204109289", UUID.randomUUID(), 5_000,
                List.of(new Fee(FeeType.DELIVERY, 4_000, 560), new Fee(FeeType.REFUSAL, 2_000, 280),
                        new Fee(FeeType.COD_COLLECTION, 400, 56)));

        // refusal with the customer's 50.00 collected: net -22.96 (generator.md 7.3)
        assertThat(new RemittanceVerified(REV1, "NILE:NE-20261126", SWIFT, "NILE", LocalDate.of(2026, 11, 30),
                -2_296, List.of(line), List.of(), "EGP").netMinor()).isEqualTo(-2_296);
        assertThatThrownBy(() -> new RemittanceVerified(REV1, "NILE:NE-20261126", SWIFT, "NILE",
                LocalDate.of(2026, 11, 30), -2_295, List.of(line), List.of(), "EGP"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("-2295");
    }

    @Test
    void adjustmentsCountTowardsTheNet() {
        Adjustment offset = new Adjustment(AdjustmentKind.PROVIDER_AP_OFFSET, -2_296, "NE-20261126",
                "PROVIDER_AP:NILE:NE-20261126");
        Line line = new Line("NE7204110001", null, 10_000, List.of(new Fee(FeeType.DELIVERY, 4_000, 560)));

        RemittanceVerified event = new RemittanceVerified(REV2, "NILE:NE-20261201", SWIFT, "NILE",
                LocalDate.of(2026, 12, 2), 10_000 - 4_560 - 2_296, List.of(line), List.of(offset), "EGP");

        assertThat(event.netMinor()).isEqualTo(3_144);
    }

    /** Swift October rev2 against rev1: two COD-fee corrections, one COD typo fixed, one AWB added. */
    @Test
    void theSwiftReissuePostsOnlyItsDifference() {
        List<Line> deltas = new ArrayList<>();
        deltas.add(new Line("SW40320210", UUID.randomUUID(), 0, List.of(new Fee(FeeType.COD_COLLECTION, 500, 70))));
        deltas.add(new Line("SW40320276", UUID.randomUUID(), 0, List.of(new Fee(FeeType.COD_COLLECTION, 500, 70))));
        deltas.add(new Line("SW40319960", UUID.randomUUID(), 58_800 - 85_800,
                List.of(new Fee(FeeType.COD_COLLECTION, 588 - 858, 82 - 120))));
        deltas.add(new Line("SW40320533", UUID.randomUUID(), 72_800,
                List.of(new Fee(FeeType.DELIVERY, 4_500, 630), new Fee(FeeType.COD_COLLECTION, 728, 102))));

        StatementRevised event = new StatementRevised(REV2, "SWIFT:SWF-2026-10", REV1, false, deltas,
                7_619_105 - 7_580_097, SWIFT, "SWIFT", LocalDate.of(2026, 11, 16), List.of(), "EGP");

        assertThat(event.netDeltaMinor()).isEqualTo(39_008);
        JsonNode json = JSON.valueToTree(event);
        assertThat(names(json)).startsWith("statementId", "statementKey", "supersedesStatementId", "banked", "lines",
                "netDeltaMinor");
        assertThat(JSON.treeToValue(json, StatementRevised.class)).isEqualTo(event);
        assertThat(StatementRevised.eventKey(REV2)).isEqualTo("StatementRevised:" + REV2);
        assertThatThrownBy(() -> new StatementRevised(REV2, "SWIFT:SWF-2026-10", REV1, false, deltas, 39_000, SWIFT,
                "SWIFT", LocalDate.of(2026, 11, 16), List.of(), "EGP"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyTheStatementLevelTypeStaysOffTheLines() {
        assertThat(List.of(SettlementExceptionType.values()))
                .filteredOn(type -> !type.isLineLevel())
                .containsExactly(SettlementExceptionType.STATEMENT_DOES_NOT_FOOT);
        assertThat(SettlementJobs.PROCESS_STATEMENT).isEqualTo("settlement.process-statement");
    }

    private static List<String> names(JsonNode node) {
        return List.copyOf(node.propertyNames());
    }
}
