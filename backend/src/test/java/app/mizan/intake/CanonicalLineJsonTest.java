package app.mizan.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code statement_line.payload} is the canonical line as JSON: a {@code kind} discriminator plus the record's
 * components, nothing derived (docs/spec/intake.md section 3.4). Consumers read it back as {@link CanonicalLine}.
 */
class CanonicalLineJsonTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static List<CanonicalLine> lines() {
        return List.of(
                new RemittanceLine(1, LineType.PARCEL, "SW40320210", "SB-10001", null, LocalDate.of(2026, 10, 5),
                        RemittanceStatus.DELIVERED, null, "DELIVERED", "EGP", 130000,
                        Map.of(FeeType.DELIVERY, 4500L, FeeType.COD_COLLECTION, 1300L), 812, 123388, 1200, null, null,
                        null, null, null),
                new BankLine(2, LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 3), "EGP", -250000,
                        "Transfer to supplier", "PO-17", "FT2631000123", "TRF", 9_750_000L),
                new CourierResponseLine(3, "SWC-2026-1187", null, "SW40319960", ResponseDecision.PARTIAL, "WEIGHT_OK",
                        "EGP", 5000, 2500, LocalDate.of(2026, 12, 2), null),
                new OpeningTbLine(4, "1210", "Cash at bank - PCB", "EGP", 1_000_000, 0),
                new OpeningItemLine(5, OpenItemType.PENDING_COD, "1200", "SWIFT", "SW40310001", "SB-09990", null, null,
                        null, null, null, LocalDate.of(2026, 9, 28), "EGP", 87000, null),
                new RemittanceLine(6, LineType.ADJUSTMENT, null, null, null, LocalDate.of(2026, 10, 31), null, null,
                        null, "EGP", 0, null, 0, 45000, null, null, AdjustmentKind.CLAIM_RECOVERY, "CLM-2026-0012",
                        null, "Claim compensation"),
                new RemittanceLine(7, LineType.PARCEL, "SW40320276", null, null, LocalDate.of(2026, 10, 9),
                        RemittanceStatus.RETURNED, ReturnReason.REFUSED, "Returned - Refused", "EGP", 0,
                        Map.of(FeeType.DELIVERY, 4000L, FeeType.REFUSAL, 1500L), 770, -6270, null, "CAIRO", null,
                        null, null, null));
    }

    @ParameterizedTest
    @MethodSource("lines")
    void aLineRoundTripsWithItsKindAndOnlyItsComponents(CanonicalLine line) {
        JsonNode json = JSON.valueToTree(line);

        assertThat(json.get("kind").asString()).isEqualTo(line.statementKind().name());
        Set<String> expected = Arrays.stream(line.getClass().getRecordComponents()).map(RecordComponent::getName)
                .collect(Collectors.toCollection(TreeSet::new));
        expected.add("kind");
        Set<String> actual = new TreeSet<>(json.propertyNames());
        assertThat(actual).isEqualTo(expected);
        assertThat(JSON.treeToValue(json, CanonicalLine.class)).isEqualTo(line);
    }

    @Test
    void derivedValuesFollowTheComponents() {
        List<CanonicalLine> lines = lines();
        RemittanceLine remittance = (RemittanceLine) lines.get(0);
        assertThat(remittance.amountMinor()).isEqualTo(123388);
        assertThat(remittance.feesTotalMinor()).isEqualTo(5800);
        assertThat(remittance.identityNetMinor()).isEqualTo(130000 - 5800 - 812);
        assertThat(lines.get(1).lineType()).isEqualTo(LineType.DEBIT);
        assertThat(lines.get(2).amountMinor()).isEqualTo(2500);
        assertThat(lines.get(3).amountMinor()).isEqualTo(1_000_000);
        assertThat(lines.get(5).reference()).isEqualTo("CLM-2026-0012");
        assertThat(lines.get(0).reference()).isEqualTo("SB-10001");
        assertThat(((RemittanceLine) lines.get(6)).identityNetMinor()).isEqualTo(-6270);
        assertThat(lines.stream().map(CanonicalLine::statementKind)).containsExactly(StatementKind.REMITTANCE,
                StatementKind.BANK, StatementKind.COURIER_RESPONSE, StatementKind.OPENING_TB,
                StatementKind.OPENING_ITEMS, StatementKind.REMITTANCE, StatementKind.REMITTANCE);
    }

    @Test
    void zeroFeesAreDroppedSoEquivalentLayoutsGiveTheSameLine() {
        RemittanceLine withZero = parcel(Map.of(FeeType.DELIVERY, 4500L, FeeType.RETURN, 0L));
        RemittanceLine without = parcel(Map.of(FeeType.DELIVERY, 4500L));
        assertThat(withZero).isEqualTo(without);
        assertThat(JSON.valueToTree(withZero).toString()).isEqualTo(JSON.valueToTree(without).toString());
        assertThat(withZero.feeMinor(FeeType.RETURN)).isZero();
        assertThat(parcel(null).fees()).isEmpty();
    }

    @Test
    void remittanceLinesKeepParcelAndAdjustmentMembersApart() {
        LocalDate day = LocalDate.of(2026, 10, 9);
        assertThatThrownBy(() -> new RemittanceLine(1, LineType.PARCEL, null, null, null, day, null, null, null, "EGP",
                0, null, 0, 0, null, null, null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemittanceLine(1, LineType.PARCEL, "SW1", null, null, day, null, null, null, "EGP",
                0, null, 0, 0, null, null, AdjustmentKind.OTHER, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemittanceLine(1, LineType.PARCEL, "SW1", null, null, day,
                RemittanceStatus.DELIVERED, ReturnReason.REFUSED, null, "EGP", 0, null, 0, 0, null, null, null, null,
                null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemittanceLine(1, LineType.ADJUSTMENT, null, null, null, day, null, null, null,
                "EGP", 0, null, 0, -1000, null, null, null, null, null, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new RemittanceLine(1, LineType.CREDIT, "SW1", null, null, day, null, null, null,
                "EGP", 0, null, 0, 0, null, null, null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aResponseWithoutADecisionColumnDerivesItFromTheAmounts() {
        LocalDate day = LocalDate.of(2026, 12, 2);
        assertThat(new CourierResponseLine(1, "T", null, "SW1", null, null, "EGP", 5000, 0, day, null).decision())
                .isEqualTo(ResponseDecision.REJECTED);
        assertThat(new CourierResponseLine(1, "T", null, "SW1", null, null, "EGP", 5000, 5000, day, null).decision())
                .isEqualTo(ResponseDecision.ACCEPTED);
        assertThat(new CourierResponseLine(1, "T", null, "SW1", null, null, "EGP", 5000, 2000, day, null).decision())
                .isEqualTo(ResponseDecision.PARTIAL);
    }

    private static RemittanceLine parcel(Map<FeeType, Long> fees) {
        long feeTotal = fees == null ? 0 : fees.values().stream().mapToLong(Long::longValue).sum();
        return new RemittanceLine(1, LineType.PARCEL, "SW40320210", null, null, LocalDate.of(2026, 10, 5),
                RemittanceStatus.DELIVERED, null, null, "EGP", 100000, fees, 0, 100000 - feeTotal, null, null, null,
                null, null, null);
    }

    @Test
    void aPayloadWithoutItsKindIsRefused() {
        assertThatThrownBy(() -> JSON.readValue("""
                {"lineNo": 4, "accountCode": "1210", "accountName": "Cash", "currency": "EGP",
                 "debitMinor": 100, "creditMinor": 0}
                """, CanonicalLine.class)).isInstanceOf(JacksonException.class);
    }
}
