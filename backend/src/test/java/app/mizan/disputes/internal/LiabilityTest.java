package app.mizan.disputes.internal;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.disputes.ExceptionType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** docs/spec/disputes.md 9.2: the claimable amount of every liability rule (ClaimableCalculatorTest of 15.2). */
class LiabilityTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    @Test
    void swiftDnrIsCappedAtTwoThousandPounds() {
        JsonNode terms = json("""
                {"DEFAULT": {"rule": "DECLARED_VALUE_CAPPED", "capMinor": 200000}}""");
        ObjectNode rule = Liability.resolve(terms, ExceptionType.DELIVERED_NOT_REMITTED);
        assertThat(Liability.apply(rule, 90600, null).claimable()).isEqualTo(90600);
        assertThat(Liability.apply(rule, 77700, null).claimable()).isEqualTo(77700);
        Liability.Outcome capped = Liability.apply(rule, 263200, null);
        assertThat(capped.claimable()).isEqualTo(200000);
        assertThat(Liability.capOf(capped.rule())).isEqualTo(200000);
        assertThat(Liability.nameOf(capped.rule())).isEqualTo("DECLARED_VALUE_CAPPED");
        assertThat(capped.known()).isTrue();
    }

    @Test
    void theTypeEntryWinsOverDefaultAndNoContractMeansFullExposure() {
        JsonNode terms = json("""
                {"DEFAULT": {"rule": "DECLARED_VALUE_CAPPED", "capMinor": 100},
                 "FEE_OVERCHARGE": {"rule": "FULL_EXPOSURE"}}""");
        assertThat(Liability.apply(Liability.resolve(terms, ExceptionType.FEE_OVERCHARGE), 1710, null).claimable())
                .isEqualTo(1710);
        assertThat(Liability.apply(Liability.resolve(terms, ExceptionType.LOST_PARCEL), 1710, null).claimable())
                .isEqualTo(100);
        assertThat(Liability.nameOf(Liability.resolve(null, ExceptionType.LOST_PARCEL))).isEqualTo("FULL_EXPOSURE");
        assertThat(Liability.apply(Liability.resolve(json("{}"), ExceptionType.CHARGEBACK), 5, null).claimable())
                .isEqualTo(5);
    }

    @Test
    void declaredValueFromTheEvidenceCapsFurther() {
        ObjectNode rule = (ObjectNode) json("""
                {"rule": "DECLARED_VALUE_CAPPED", "capMinor": 200000}""");
        assertThat(Liability.apply(rule, 150000, json("{\"declaredValueMinor\": 120000}")).claimable())
                .isEqualTo(120000);
    }

    @Test
    void weightBandsPickTheFirstBandThatFits() {
        ObjectNode rule = (ObjectNode) json("""
                {"rule": "FLAT_CAP_BY_WEIGHT", "bands": [{"maxGrams": 1000, "capMinor": 5000},
                                                       {"maxGrams": 5000, "capMinor": 15000}]}""");
        assertThat(Liability.apply(rule, 20000, json("{\"weightGrams\": 800}")).claimable()).isEqualTo(5000);
        assertThat(Liability.apply(rule, 20000, json("{\"weightGrams\": 3000}")).claimable()).isEqualTo(15000);
        assertThat(Liability.apply(rule, 4000, json("{\"weightGrams\": 3000}")).claimable()).isEqualTo(4000);
    }

    @Test
    void valuePlusShippingNeedsBothFacts() {
        ObjectNode rule = (ObjectNode) json("{\"rule\": \"VALUE_PLUS_SHIPPING\"}");
        assertThat(Liability.apply(rule, 50000, json("{\"declaredValueMinor\": 30000, \"shippingMinor\": 4000}"))
                .claimable()).isEqualTo(34000);
        assertThat(Liability.apply(rule, 50000, json("{\"declaredValueMinor\": 30000}")).claimable())
                .isEqualTo(50000);
    }

    @Test
    void anUnknownRuleClaimsTheExposureAndSaysSo() {
        Liability.Outcome outcome = Liability.apply((ObjectNode) json("{\"rule\": \"MOON_RULE\"}"), 700, null);
        assertThat(outcome.claimable()).isEqualTo(700);
        assertThat(outcome.known()).isFalse();
    }

    @Test
    void anInformationalExceptionHasNothingToClaim() {
        assertThat(Liability.apply(Liability.fullExposure(), 0, null).claimable()).isZero();
    }
}
