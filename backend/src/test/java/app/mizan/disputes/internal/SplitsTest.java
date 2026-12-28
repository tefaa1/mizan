package app.mizan.disputes.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import app.mizan.disputes.RecoveryComponent;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** docs/spec/disputes.md 9.8 and 9.9 (LumpSumTest and VatSplitTest of 15.2). */
class SplitsTest {

    static Splits.Target fee(long exposure, long vat, long amount) {
        return new Splits.Target(UUID.randomUUID(), RecoveryComponent.FEE, exposure, vat, amount);
    }

    static Splits.Target cod(long amount) {
        return new Splits.Target(UUID.randomUUID(), RecoveryComponent.COD, amount, 0, amount);
    }

    @Test
    void codCarriesNoVatAndFeesCarryTheirNaturalVatHalfUp() {
        // Nile overcharge: 15.00 net + 2.10 VAT = 17.10
        assertThat(Splits.vat(List.of(cod(90600), fee(1710, 210, 1710)), 0, true)).containsExactly(0, 210);
        // half of 17.10 = 8.55, natural VAT 1.05
        assertThat(Splits.naturalVat(fee(1710, 210, 855))).isEqualTo(105);
        // 333 * 210 / 1710 = 40.89 -> 41
        assertThat(Splits.naturalVat(fee(1710, 210, 333))).isEqualTo(41);
    }

    @Test
    void aStatedVatIsSpreadOverTheFeeLinesByLargestRemainder() {
        long[] vat = Splits.vat(List.of(fee(1710, 210, 1710), fee(1710, 210, 1710), cod(500)), 421, true);
        assertThat(vat[0] + vat[1]).isEqualTo(421);
        assertThat(vat[2]).isZero();
        assertThat(vat[0]).isEqualTo(211); // ties break by the lower index
    }

    @Test
    void aStatedVatIsIgnoredWhenTheAllocationsDoNotCoverTheRecovery() {
        assertThat(Splits.vat(List.of(fee(1710, 210, 1710)), 999, false)).containsExactly(210);
    }

    @Test
    void lumpSumSharesFollowTheWeightsAndAddUp() {
        long[] shares = Splits.lumpSum(100000, new long[] {90600, 77700, 200000});
        assertThat(shares[0] + shares[1] + shares[2]).isEqualTo(100000);
        assertThat(shares).containsExactly(24599, 21097, 54304);
        assertThat(Splits.lumpSum(2, new long[] {1, 1, 1})).containsExactly(1, 1, 0);
        assertThat(Splits.nonZero(new long[] {0, 3, 0, 1})).containsExactly(1, 3);
    }

    @Test
    void aLumpSumAboveTheOutstandingTotalIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> Splits.lumpSum(11, new long[] {5, 5}));
        assertThatIllegalArgumentException().isThrownBy(() -> Splits.lumpSum(1, new long[] {0, 0}));
    }
}
