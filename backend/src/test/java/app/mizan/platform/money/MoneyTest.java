package app.mizan.platform.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class MoneyTest {

    @Test
    void arithmeticIsExactInMinorUnits() {
        Money price = Money.of(125050, "EGP");
        Money fee = Money.of(1999, "EGP");

        assertThat(price.plus(fee)).isEqualTo(Money.of(127049, "EGP"));
        assertThat(price.minus(fee)).isEqualTo(Money.of(123051, "EGP"));
        assertThat(fee.minus(price)).isEqualTo(Money.of(-123051, "EGP"));
        assertThat(fee.negate()).isEqualTo(Money.of(-1999, "EGP"));
        assertThat(fee.negate().abs()).isEqualTo(fee);
        assertThat(fee.abs()).isSameAs(fee);
        assertThat(Money.zero("KWD")).isEqualTo(new Money(0, "KWD"));
        assertThat(Money.zero("EGP").isZero()).isTrue();
        assertThat(fee.isPositive()).isTrue();
        assertThat(fee.negate().isNegative()).isTrue();
        assertThat(fee.isNegative()).isFalse();
    }

    @Test
    void currenciesNeverMix() {
        Money egp = Money.of(100, "EGP");
        Money sar = Money.of(100, "SAR");

        assertThatThrownBy(() -> egp.plus(sar)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("EGP").hasMessageContaining("SAR");
        assertThatThrownBy(() -> egp.minus(sar)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> egp.compareTo(sar)).isInstanceOf(IllegalArgumentException.class);
        assertThat(egp).isNotEqualTo(sar);
    }

    @Test
    void onlySupportedIsoCodesAreAccepted() {
        assertThat(Currencies.supported()).contains("EGP", "SAR", "AED", "USD", "KWD");
        assertThat(Currencies.minorUnits("EGP")).isEqualTo(2);
        assertThat(Currencies.minorUnits("KWD")).isEqualTo(3);
        assertThat(Currencies.isSupported("egp")).isFalse();
        assertThat(Currencies.isSupported(null)).isFalse();

        assertThatThrownBy(() -> Money.of(1, "egp")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of(1, "XXX")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported currency");
        assertThatThrownBy(() -> Money.of(1, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void overflowFailsInsteadOfWrappingAround() {
        Money max = Money.of(Long.MAX_VALUE, "EGP");
        Money min = Money.of(Long.MIN_VALUE, "EGP");

        assertThatThrownBy(() -> max.plus(Money.of(1, "EGP"))).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> min.minus(Money.of(1, "EGP"))).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(min::negate).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(min::abs).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void decimalsAreParsedWithAnExplicitRounding() {
        assertThat(Money.ofMajor(new BigDecimal("1250.505"), "EGP", RoundingMode.HALF_UP).minor()).isEqualTo(125051);
        assertThat(Money.ofMajor(new BigDecimal("1250.505"), "EGP", RoundingMode.HALF_EVEN).minor()).isEqualTo(125050);
        assertThat(Money.ofMajor(new BigDecimal("-1250.505"), "EGP", RoundingMode.HALF_UP).minor()).isEqualTo(-125051);
        assertThat(Money.ofMajor(new BigDecimal("0.1255"), "KWD", RoundingMode.HALF_EVEN).minor()).isEqualTo(126);
        assertThat(Money.ofMajor(new BigDecimal("12"), "EGP", RoundingMode.UNNECESSARY).minor()).isEqualTo(1200);
        assertThat(Money.ofMajor(new BigDecimal("1E+3"), "EGP", RoundingMode.UNNECESSARY).minor()).isEqualTo(100000);

        assertThatThrownBy(() -> Money.ofMajor(new BigDecimal("1.005"), "EGP", RoundingMode.UNNECESSARY))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Money.ofMajor(new BigDecimal("1E+30"), "EGP", RoundingMode.HALF_UP))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Money.ofMajor(null, "EGP", RoundingMode.HALF_UP))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Money.ofMajor(BigDecimal.ONE, "EGP", null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void majorUnitsAndTheDisplayFormKeepTheCurrencysDecimals() {
        assertThat(Money.of(125050, "EGP").toMajor()).isEqualTo(new BigDecimal("1250.50"));
        assertThat(Money.of(-125, "KWD").toMajor()).isEqualTo(new BigDecimal("-0.125"));

        assertThat(Money.of(125050, "EGP").format()).isEqualTo("1,250.50 EGP");
        assertThat(Money.of(123456789012L, "EGP").format()).isEqualTo("1,234,567,890.12 EGP");
        assertThat(Money.of(-125, "KWD").format()).isEqualTo("-0.125 KWD");
        assertThat(Money.of(5, "EGP").format()).isEqualTo("0.05 EGP");
        assertThat(Money.zero("EGP").format()).isEqualTo("0.00 EGP");
        assertThat(Money.of(125050, "EGP")).hasToString("1,250.50 EGP");
    }

    @Test
    void amountsOfOneCurrencyAreOrdered() {
        List<Money> amounts = new ArrayList<>(List.of(Money.of(300, "EGP"), Money.of(-5, "EGP"), Money.of(20, "EGP")));

        Collections.sort(amounts);

        assertThat(amounts).extracting(Money::minor).containsExactly(-5L, 20L, 300L);
    }

    @Test
    void jsonCarriesMinorUnitsAndTheCurrency() {
        JsonMapper json = JsonMapper.builder().build();

        JsonNode node = json.readTree(json.writeValueAsString(Money.of(125050, "EGP")));

        assertThat(node.size()).as("only the record components: %s", node).isEqualTo(2);
        assertThat(node.get("minor").isIntegralNumber()).isTrue();
        assertThat(node.get("minor").longValue()).isEqualTo(125050);
        assertThat(node.get("currency").asString()).isEqualTo("EGP");
        assertThat(json.readValue("{\"minor\": -42, \"currency\": \"KWD\"}", Money.class))
                .isEqualTo(Money.of(-42, "KWD"));
    }
}
