package app.mizan.ai.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class WilsonTest {

    @Test
    void boundsMatchTheKnownValues() {
        Wilson half = Wilson.of(5, 10);
        assertThat(half.lower()).isCloseTo(0.2366, within(0.0005));
        assertThat(half.upper()).isCloseTo(0.7634, within(0.0005));
        assertThat(Wilson.of(10, 10).upper()).isEqualTo(1);
        assertThat(Wilson.of(0, 20)).isEqualTo(new Wilson(0, 20, 0, 0.15, "rule-of-three"));
        assertThat(Wilson.of(0, 1).upper()).isEqualTo(1);
    }
}
