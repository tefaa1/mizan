package app.mizan.intake.internal.read;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.internal.parse.GoldenFiles;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** The built-in MT940 parser on the generator's DTB statement (docs/spec/generator.md 3.6). */
class Mt940ParserTest {

    @Test
    void dtbBalancesAndEntries() {
        String text = new String(GoldenFiles.file("dtb-statement-2026-11.mt940"), StandardCharsets.UTF_8);
        assertThat(Mt940.looksLike(text)).isTrue();
        Mt940.Statement statement = Mt940.parse(text);
        assertThat(statement.opening().amount()).isEqualByComparingTo(new BigDecimal("134402.35"));
        assertThat(statement.closing().amount()).isEqualByComparingTo(new BigDecimal("325965.86"));
        assertThat(statement.opening().currency()).isEqualTo("EGP");
        assertThat(statement.entries()).isNotEmpty();
        BigDecimal movement = statement.entries().stream().map(Mt940.Entry::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(statement.opening().amount().add(movement)).isEqualByComparingTo(statement.closing().amount());
        assertThat(statement.entries()).allSatisfy(entry -> assertThat(entry.valueDate()).isNotNull());
        assertThat(statement.entries()).anySatisfy(entry -> assertThat(entry.narration()).isNotBlank());
        assertThat(statement.reference()).isNotBlank();
        assertThat(statement.accountRef()).isNotBlank();
    }
}
