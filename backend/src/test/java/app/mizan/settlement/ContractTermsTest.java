package app.mizan.settlement;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.settlement.ContractTerms.CodFee;
import app.mizan.settlement.ContractTerms.LiabilityRule;
import app.mizan.settlement.ContractTerms.LiabilityRuleKind;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link ContractTerms} is SPEC 5.5a: the generator's seed contracts read into it, validate, and write back member for
 * member; Bean Validation names what a broken contract lacks.
 */
class ContractTermsTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static ValidatorFactory validators;
    static Validator validator;

    @BeforeAll
    static void startValidation() {
        validators = Validation.buildDefaultValidatorFactory();
        validator = validators.getValidator();
    }

    @AfterAll
    static void stopValidation() {
        validators.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SWIFT", "NILE", "SHIPHUB", "LOTUS", "CANAL"})
    void everySeedContractReadsValidatesAndWritesBackUnchanged(String provider) {
        JsonNode source = JSON.readTree(seedContract(provider));

        ContractTerms terms = JSON.treeToValue(source, ContractTerms.class);

        assertThat(validator.validate(terms)).isEmpty();
        assertThat(JSON.readTree(JSON.writeValueAsString(terms))).as("no member lost or added").isEqualTo(source);
    }

    @Test
    void theSeedTermsCarryWhatTheFeeAuditNeeds() {
        ContractTerms nile = terms("NILE");
        assertThat(nile.rateCard()).hasSize(15).allSatisfy(row -> {
            assertThat(row.feeType()).isEqualTo(FeeType.DELIVERY);
            assertThat(nile.zones()).containsKey(row.zone());
        });
        assertThat(nile.codFee()).isEqualTo(new CodFee(75, 400L, 4000L));
        assertThat(nile.refusalFee().customerMinor()).isEqualTo(5000L);
        assertThat(nile.lag().expectedBd()).isEqualTo(4);
        assertThat(nile.lag().graceBd()).isEqualTo(2);
        assertThat(nile.rounding().mode().toJava()).isEqualTo(java.math.RoundingMode.HALF_UP);

        ContractTerms shiphub = terms("SHIPHUB");
        assertThat(shiphub.rateCard()).isEmpty();
        assertThat(shiphub.aggregatorFeeMinor()).isEqualTo(500L);
        assertThat(shiphub.carriers()).containsExactly("LOTUS", "CANAL");

        ContractTerms swift = terms("SWIFT");
        assertThat(swift.liability().get("DELIVERED_NOT_REMITTED"))
                .isEqualTo(new LiabilityRule(LiabilityRuleKind.DECLARED_VALUE_CAPPED, 200_000L, null));
        assertThat(swift.claimWindowsBd()).containsEntry("FEE_OVERCHARGE", 20).containsEntry("DELIVERED_NOT_REMITTED", 60);
    }

    @Test
    void theStoredFormHasNoRateCardAndReadersPutItBack() {
        ContractTerms swift = terms("SWIFT");
        ObjectNode stored = (ObjectNode) JSON.valueToTree(swift);
        stored.remove("rateCard");

        ContractTerms reassembled = JSON.treeToValue(stored, ContractTerms.class).withRateCard(swift.rateCard());

        assertThat(reassembled).isEqualTo(swift);
        assertThat(swift.withRateCard(List.of()).rateCard()).isEmpty();
    }

    @Test
    void validationNamesTheBrokenRules() {
        ContractTerms swift = terms("SWIFT");
        ContractTerms broken = new ContractTerms(swift.currency(), swift.zones(), swift.rateCard(), swift.extraKgMinor(),
                new CodFee(100, 6000L, 5000L), swift.returnFeeMinor(), swift.refusalFee(), null, null,
                swift.vatRateBp(), swift.rounding(), swift.tolerance(), swift.payout(), swift.lag(),
                swift.claimWindowsBd(),
                Map.of("LOST_PARCEL", new LiabilityRule(LiabilityRuleKind.DECLARED_VALUE_CAPPED, null, null)),
                swift.responseTimeBd());

        assertThat(messages(validator.validate(broken))).containsExactlyInAnyOrder(
                "codFee.minMinor must not exceed codFee.maxMinor",
                "liability must contain a DEFAULT rule",
                "liability rule lacks capMinor or weightCaps");
    }

    @Test
    void missingMembersAreReportedNotDefaulted() {
        ObjectNode source = (ObjectNode) JSON.readTree(seedContract("NILE"));
        source.remove("lag");
        source.remove("tolerance");
        source.put("vatRateBp", 12_000);

        Set<String> paths = validator.validate(JSON.treeToValue(source, ContractTerms.class)).stream()
                .map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet());

        assertThat(paths).containsExactlyInAnyOrder("lag", "tolerance", "vatRateBp");
    }

    static ContractTerms terms(String provider) {
        return JSON.readValue(seedContract(provider), ContractTerms.class);
    }

    /** The generator's contract file (SPEC 5.5a) for a seed provider. */
    static String seedContract(String provider) {
        try (InputStream in = ContractTermsTest.class.getResourceAsStream("/seed/contracts/" + provider + ".json")) {
            assertThat(in).as("seed contract %s", provider).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> messages(Set<ConstraintViolation<ContractTerms>> violations) {
        return violations.stream().map(ConstraintViolation::getMessage).toList();
    }
}
