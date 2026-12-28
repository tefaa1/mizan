package app.mizan.disputes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The public API records of disputes: validation in the producer's code and the JSON shape of the job payloads. */
class DisputesApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID ENTITY = UUID.fromString("00000000-0000-0000-0004-000000000001");
    private static final UUID NILE = UUID.fromString("00000000-0000-0000-0005-000000000002");

    private static ExceptionDraft overcharge(String evidenceKey, long exposureMinor, String awb) {
        JsonNode evidence = JSON.readTree("""
                {"feeType": "DELIVERY", "vatMinor": 210, "chargedMinor": 5500, "expectedMinor": 4000,
                 "rows": [{"source": "STATEMENT_LINE", "reference": "NE-20261104#12",
                           "fields": {"AWB": "NE7204107783", "Fee": "DELIVERY", "Charged": "55.00"}}]}
                """);
        return new ExceptionDraft(ENTITY, ExceptionType.FEE_OVERCHARGE, evidenceKey, NILE, UUID.randomUUID(), awb,
                UUID.randomUUID(), List.of(UUID.randomUUID()), exposureMinor, "EGP", LocalDate.of(2026, 11, 8),
                evidence);
    }

    @Test
    void aDraftKeepsWhatTheProducerStated() {
        ExceptionDraft draft = overcharge("FEE_OVERCHARGE:NILE:NE-20261104:NE7204107783:DELIVERY", 1710,
                "NE7204107783");

        assertThat(draft.exposureMinor()).isEqualTo(1710);
        assertThat(draft.evidence().get("feeType").asString()).isEqualTo("DELIVERY");
        assertThat(draft.statementLineIds()).hasSize(1);
    }

    @Test
    void aDraftRejectsWhatDisputesCouldNotStore() {
        assertThatIllegalArgumentException().isThrownBy(() -> overcharge(" padded", 1710, "NE1"));
        assertThatIllegalArgumentException().isThrownBy(() -> overcharge("", 1710, "NE1"));
        assertThatIllegalArgumentException().isThrownBy(() -> overcharge("K".repeat(301), 1710, "NE1"));
        assertThat(overcharge("K", 0, "NE1").exposureMinor()).isZero(); // informational exceptions (build phase)
        assertThatIllegalArgumentException().isThrownBy(() -> overcharge("K", -5, "NE1"));
        assertThatIllegalArgumentException().isThrownBy(() -> overcharge("K", 100, "NE 1"));
        assertThatIllegalArgumentException().isThrownBy(() -> new ExceptionDraft(ENTITY, ExceptionType.LOST_PARCEL,
                "K", NILE, null, null, null, null, 100, "egp", LocalDate.of(2026, 12, 2), null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ExceptionDraft(ENTITY, ExceptionType.LOST_PARCEL,
                "K", NILE, null, null, null, null, 100, "EGP", LocalDate.of(2026, 12, 2), JSON.readTree("[1]")));
        assertThatNullPointerException().isThrownBy(() -> new ExceptionDraft(null, ExceptionType.LOST_PARCEL,
                "K", NILE, null, null, null, null, 100, "EGP", LocalDate.of(2026, 12, 2), null));
    }

    @Test
    void optionalMembersDefault() {
        ExceptionDraft draft = new ExceptionDraft(ENTITY, ExceptionType.LOST_PARCEL, "LOST_PARCEL:NILE:NE1", NILE,
                null, null, null, null, 100, "EGP", LocalDate.of(2026, 12, 2), null);

        assertThat(draft.statementLineIds()).isEmpty();
        assertThat(draft.evidence()).isNull();
        assertThat(new RaiseExceptions(null).drafts()).isEmpty();
    }

    @Test
    void raiseExceptionsIsImmutableAndBounded() {
        List<ExceptionDraft> drafts = new ArrayList<>(List.of(overcharge("K1", 10, "A1")));
        RaiseExceptions payload = new RaiseExceptions(drafts);
        drafts.add(overcharge("K2", 10, "A2"));

        assertThat(payload.drafts()).hasSize(1);
        assertThatIllegalArgumentException().isThrownBy(() -> new RaiseExceptions(
                Collections.nCopies(RaiseExceptions.MAX_DRAFTS + 1, overcharge("K", 10, "A"))));
    }

    @Test
    void theRaiseExceptionsJobPayloadSurvivesJson() {
        RaiseExceptions payload = new RaiseExceptions(List.of(
                overcharge("FEE_OVERCHARGE:NILE:NE-20261104:NE7204107783:DELIVERY", 1710, "NE7204107783")));

        String json = JSON.writeValueAsString(payload);
        RaiseExceptions back = JSON.readValue(json, RaiseExceptions.class);

        assertThat(back).isEqualTo(payload);
        assertThat(JSON.readTree(json).get("drafts").get(0).get("triggerDate").asString()).isEqualTo("2026-11-08");
        assertThat(JSON.readTree(json).get("drafts").get(0).get("type").asString()).isEqualTo("FEE_OVERCHARGE");
    }

    @Test
    void theDetectPayloadAndItsDedupeKey() {
        Detect detect = new Detect(LocalDate.of(2026, 12, 16));

        assertThat(detect.dedupeKey()).isEqualTo("detect:2026-12-16");
        assertThat(JSON.readValue(JSON.writeValueAsString(detect), Detect.class)).isEqualTo(detect);
        assertThat(JSON.readTree(JSON.writeValueAsString(detect)).propertyNames()).containsExactly("asOf");
    }

    @Test
    void businessEventKeysFollowSpec43() {
        UUID recovery = UUID.fromString("0190a0b0-0000-7000-8000-000000000001");
        UUID exception = UUID.fromString("0190a0b0-0000-7000-8000-000000000002");

        assertThat(ClaimRecovered.eventKey(recovery)).isEqualTo("ClaimRecovered:" + recovery);
        assertThat(WriteOffApproved.eventKey(exception)).isEqualTo("WriteOffApproved:" + exception);
        assertThat(DisputesJobs.RAISE_EXCEPTIONS).isEqualTo("disputes.raise-exceptions");
        assertThat(DisputesJobs.PROCESS_RESPONSE).isEqualTo("disputes.process-response");
        assertThat(DisputesJobs.DETECT).isEqualTo("disputes.detect");
    }

    @Test
    void claimRecoveredCarriesTheSpecMembers() {
        UUID exception = UUID.randomUUID();
        ClaimRecovered event = new ClaimRecovered(UUID.randomUUID(), UUID.randomUUID(), "SWIFT",
                RecoveryKind.CREDIT_NOTE, LocalDate.of(2026, 12, 2), "REMIT:SWIFT:CN-SWC-2026-1187",
                List.of(new ClaimRecovered.Allocation(exception, "SW40319948", RecoveryComponent.COD, null, 90600, 0),
                        new ClaimRecovered.Allocation(UUID.randomUUID(), "SW40319970", RecoveryComponent.COD, null,
                                77700, 0)),
                "EGP");

        assertThat(event.totalMinor()).isEqualTo(168300);
        JsonNode json = JSON.valueToTree(event);
        assertThat(json.propertyNames()).contains("recoveryId", "claimId", "providerCode", "kind", "documentDate",
                "receivableKey", "allocations");
        assertThat(json.get("allocations").get(0).propertyNames()).contains("exceptionId", "awb", "component",
                "feeType", "amountMinor", "vatMinor");
        assertThatIllegalArgumentException().isThrownBy(() -> new ClaimRecovered.Allocation(exception, "A",
                RecoveryComponent.FEE, null, 100, 14));
        assertThatIllegalArgumentException().isThrownBy(() -> new ClaimRecovered.Allocation(exception, "A",
                RecoveryComponent.COD, null, 100, 101));
        assertThatIllegalArgumentException().isThrownBy(() -> new ClaimRecovered(UUID.randomUUID(),
                UUID.randomUUID(), "SWIFT", RecoveryKind.CREDIT_NOTE, LocalDate.of(2026, 12, 2), "REMIT:SWIFT:CN-1",
                List.of(), "EGP"));
    }

    @Test
    void writeOffApprovedCarriesTheSpecMembers() {
        WriteOffApproved event = new WriteOffApproved(UUID.randomUUID(), "NE7204107783", RecoveryComponent.FEE, 1710,
                "DELIVERY", "NILE", "EGP");

        assertThat(JSON.valueToTree(event).propertyNames()).contains("exceptionId", "awb", "component",
                "amountMinor");
        assertThatIllegalArgumentException().isThrownBy(() -> new WriteOffApproved(UUID.randomUUID(), "A",
                RecoveryComponent.COD, 0, null, "SWIFT", "EGP"));
        assertThatIllegalArgumentException().isThrownBy(() -> new WriteOffApproved(UUID.randomUUID(), "A",
                RecoveryComponent.COD, 100, "DELIVERY", "SWIFT", "EGP"));
    }

    @Test
    void closableAndWithdrawableStates() {
        assertThat(List.of(ExceptionState.values()).stream().filter(ExceptionState::closable))
                .containsExactlyInAnyOrder(ExceptionState.RECOVERED, ExceptionState.WRITTEN_OFF,
                        ExceptionState.EXPIRED);
        assertThat(List.of(ClaimState.values()).stream().filter(state -> !state.withdrawable()))
                .containsExactlyInAnyOrder(ClaimState.SETTLED, ClaimState.CLOSED, ClaimState.WITHDRAWN);
    }
}
