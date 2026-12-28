package app.mizan.seed.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EgCalendarAndContractTest {

    private final EgCalendar cal = EgCalendar.INSTANCE;

    private static LocalDate d(String iso) {
        return LocalDate.parse(iso);
    }

    @Test
    void weekendIsFridayAndSaturdayAndHolidaysAreSkipped() {
        assertThat(cal.isBusinessDay(d("2026-11-27"))).isFalse(); // Friday
        assertThat(cal.isBusinessDay(d("2026-11-28"))).isFalse(); // Saturday
        assertThat(cal.isBusinessDay(d("2026-11-29"))).isTrue(); // Sunday
        assertThat(cal.isBusinessDay(d("2026-10-06"))).isFalse(); // Armed Forces Day (Tuesday)
        assertThat(cal.holidays()).contains(d("2026-10-06"), d("2027-01-07"));
        assertThat(d("2026-11-01").getDayOfWeek().name()).isEqualTo("SUNDAY");
        assertThat(d("2026-12-02").getDayOfWeek().name()).isEqualTo("WEDNESDAY");
    }

    @Test
    void addAndCountBusinessDays() {
        assertThat(cal.addBusinessDays(d("2026-11-05"), 20)).isEqualTo(d("2026-12-03"));
        assertThat(cal.addBusinessDays(d("2026-11-08"), 20)).isEqualTo(d("2026-12-06"));
        assertThat(cal.addBusinessDays(d("2026-12-02"), 10)).isEqualTo(d("2026-12-16"));
        assertThat(cal.addBusinessDays(d("2026-10-07"), -1)).isEqualTo(d("2026-10-05")); // skips the holiday
        assertThat(cal.addBusinessDays(d("2026-11-27"), 0)).isEqualTo(d("2026-11-27"));
        assertThat(cal.businessDaysBetween(d("2026-10-04"), d("2026-12-02"))).isEqualTo(42);
        assertThat(cal.businessDaysBetween(d("2026-12-02"), d("2026-10-04"))).isEqualTo(-42);
        assertThat(cal.businessDaysBetween(d("2026-11-27"), d("2026-11-28"))).isZero();
        assertThat(cal.nextBusinessDay(d("2026-11-26"))).isEqualTo(d("2026-11-29"));
        assertThat(cal.onOrAfter(d("2026-11-28"))).isEqualTo(d("2026-11-29"));
    }

    @Test
    void contractsLoadAndPriceByZoneWeightAndCod() {
        Map<String, Contract> all = Contract.loadAll();
        assertThat(all).containsOnlyKeys("SWIFT", "NILE", "LOTUS", "CANAL", "SHIPHUB");
        Contract nile = all.get("NILE");
        assertThat(nile.zoneOf("Giza")).isEqualTo("CAIRO");
        assertThat(nile.deliveryFee("CAIRO", 1000)).isEqualTo(4000);
        assertThat(nile.deliveryFee("CAIRO", 1001)).isEqualTo(5000);
        assertThat(nile.deliveryFee("UPPER", 3000)).isEqualTo(8500);
        assertThat(nile.deliveryFee("UPPER", 4200)).isEqualTo(8500 + 2 * 800); // two started kilograms
        assertThat(nile.codFee(10_000)).isEqualTo(400); // 0.75% = 75 -> min 4.00
        assertThat(nile.codFee(111_600)).isEqualTo(837); // exactly 8.37
        assertThat(nile.codFee(10_000_000)).isEqualTo(4000); // max 40.00
        assertThat(nile.codFee(0)).isZero();
        assertThat(nile.codFee(-27_900)).isZero();
        assertThat(nile.vat(4000)).isEqualTo(560);
        assertThat(nile.vat(837)).isEqualTo(117); // 117.18
        assertThat(nile.refusalCustomerMinor()).isEqualTo(5000);
        Contract swift = all.get("SWIFT");
        assertThat(swift.expectedLagBd() + swift.graceBd()).isEqualTo(28);
        assertThat(swift.claimable("DELIVERED_NOT_REMITTED", 263_200)).isEqualTo(200_000);
        assertThat(swift.claimable("DELIVERED_NOT_REMITTED", 90_600)).isEqualTo(90_600);
        assertThat(swift.claimable("FEE_OVERCHARGE", 1_710)).isEqualTo(1_710);
        assertThat(nile.claimWindowsBd()).containsEntry("FEE_OVERCHARGE", 20);
        assertThat(all.get("SHIPHUB").aggregatorFeeMinor()).isEqualTo(500);
        assertThat(all.get("SHIPHUB").terms().get("carriers").toString()).contains("LOTUS", "CANAL");
        assertThatThrownBy(() -> nile.zoneOf("Atlantis")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void amountsRenderAndParse() {
        assertThat(Amounts.plain(123_450)).isEqualTo("1234.50");
        assertThat(Amounts.grouped(-123_456_789)).isEqualTo("-1,234,567.89");
        assertThat(Amounts.arabicIndic(-123_456)).isEqualTo("(١٬٢٣٤٫٥٦)");
        assertThat(Amounts.parseArabicIndic("(١٬٢٣٤٫٥٦)")).isEqualTo(-123_456);
        assertThat(Amounts.mt940(-5_000)).isEqualTo("50,00");
        assertThat(Amounts.vatInGross(5_000, 1400)).isEqualTo(614);
        assertThat(Amounts.kg(650)).isEqualTo("0.65");
        assertThat(Amounts.divideHalfUp(-5, 10)).isEqualTo(-1); // half away from zero
    }

    @Test
    void largestRemainderSplitsExactly() {
        long[] parts = Drafts.largestRemainder(1000, new long[] {1, 1, 1});
        assertThat(parts).containsExactly(334, 333, 333);
        assertThat(Drafts.largestRemainder(10_000, new long[] {24_900, 32_900, 0}))
                .containsExactly(4308, 5692, 0);
    }
}
