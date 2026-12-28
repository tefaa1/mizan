package app.mizan.close.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Close without Spring or a database: template, task state rules, FX math, true-up arithmetic (r2b 12.1). */
class CloseUnitTest {

    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void theEgTemplateHasSeventeenTasksWithUniqueOrdinalsAndKnownCheckKeys() {
        List<CloseTemplate.Task> tasks = new CloseTemplate(json).standard();
        assertThat(tasks).hasSize(17);
        assertThat(new HashSet<>(tasks.stream().map(CloseTemplate.Task::ordinal).toList())).hasSize(17);
        assertThat(new HashSet<>(tasks.stream().map(CloseTemplate.Task::taskKey).toList())).hasSize(17);
        assertThat(tasks.stream().filter(t -> "CHECK".equals(t.kind())).map(CloseTemplate.Task::checkKey))
                .containsExactlyInAnyOrderElementsOf(CloseTemplate.CHECK_KEYS);
        assertThat(tasks.stream().filter(t -> "PROCEDURE".equals(t.kind())).map(CloseTemplate.Task::procedure))
                .containsExactlyInAnyOrderElementsOf(CloseTemplate.PROCEDURES);
        assertThat(tasks.stream().filter(t -> !t.required()).map(CloseTemplate.Task::taskKey))
                .containsExactlyInAnyOrder("check.fee_vat_pending", "manual.late_postings_reviewed");
        assertThat(tasks).allMatch(t -> !t.nameAr().isBlank() && t.dueBd() >= 1 && t.dueBd() <= 5);
    }

    @Test
    void anUnknownCheckKeyInAnOverrideIsRefused() {
        assertThatThrownBy(() -> CloseTemplate.parse(json.readTree("""
                {"tasks": [{"ordinal": 1, "taskKey": "check.x", "kind": "CHECK", "checkKey": "x"}]}
                """))).isInstanceOf(IllegalArgumentException.class);
    }

    static CloseStore.TaskRow task(String state, String severity) {
        return new CloseStore.TaskRow(UUID.randomUUID(), null, null, "2026-11", "check.x", "CHECK", "x", null, "x",
                "x", 1, true, severity, LocalDate.of(2026, 12, 3), "accountant", state, null, null, null, null, null,
                null, null, null, null, null, null, null, 0);
    }

    @Test
    void checkOutcomesMoveTasksAsSection72Says() {
        CloseCheck.Outcome pass = CloseCheck.Outcome.of(0, List.of());
        CloseCheck.Outcome fail = CloseCheck.Outcome.of(2, List.of());
        CloseCheck.Outcome warn = new CloseCheck.Outcome("WARN", 1, List.of());
        assertThat(CloseService.nextState(task("NOT_STARTED", "BLOCKING"), pass)).isEqualTo("DONE");
        assertThat(CloseService.nextState(task("BLOCKED", "BLOCKING"), pass)).isEqualTo("DONE");
        assertThat(CloseService.nextState(task("NOT_STARTED", "BLOCKING"), fail)).isEqualTo("BLOCKED");
        assertThat(CloseService.nextState(task("DONE", "BLOCKING"), fail)).isEqualTo("BLOCKED");
        assertThat(CloseService.nextState(task("WAIVED", "BLOCKING"), fail)).isEqualTo("WAIVED");
        assertThat(CloseService.nextState(task("NOT_STARTED", "BLOCKING"), CloseCheck.Outcome.pending()))
                .isEqualTo("NOT_STARTED");
        assertThat(CloseService.nextState(task("NOT_STARTED", "INFO"), warn)).isEqualTo("NOT_STARTED");
        assertThat(CloseService.nextState(task("NOT_STARTED", "BLOCKING"), CloseCheck.Outcome.notApplicable()))
                .isEqualTo("DONE");
    }

    @Test
    void evidenceIsCappedAtFifty() {
        List<CloseCheck.Evidence> many = java.util.stream.IntStream.range(0, 70)
                .mapToObj(i -> new CloseCheck.Evidence("BANK_LINE", "id" + i, "l", null)).toList();
        CloseCheck.Outcome outcome = CloseCheck.Outcome.of(70, many);
        assertThat(outcome.violations()).isEqualTo(70);
        assertThat(outcome.evidence()).hasSize(50);
    }

    @Test
    void fxRevaluationRoundsHalfUpAcrossCurrencyDigits() {
        // 1,000.00 USD at 50.1234 EGP = 50,123.40 EGP
        assertThat(Procedures.revalue(100_000, new BigDecimal("50.1234"), "USD", "EGP")).isEqualTo(5_012_340);
        // half up on the last minor unit, both signs
        assertThat(Procedures.revalue(1, new BigDecimal("0.5"), "USD", "EGP")).isEqualTo(1);
        assertThat(Procedures.revalue(-1, new BigDecimal("0.5"), "USD", "EGP")).isEqualTo(-1);
        // a 3-digit transaction currency into a 2-digit functional currency: 1.000 KWD at 160.5 = 160.50
        assertThat(Procedures.revalue(1_000, new BigDecimal("160.5"), "KWD", "EGP")).isEqualTo(16_050);
    }

    @Test
    void trueUpVarianceIsCountedPlusInTransitMinusBook() {
        Procedures.TrueUp t = Procedures.TrueUp.compute(Map.of("SKU-A", 10L, "SKU-B", 2L),
                Map.of("SKU-A", 1_500L, "SKU-B", 20_000L, "SKU-C", 900L), Map.of("SKU-C", new long[] {3, 2_700}),
                60_000);
        assertThat(t.counted()).isEqualTo(55_000);
        assertThat(t.inTransit()).isEqualTo(2_700);
        assertThat(t.variance()).isEqualTo(-2_300);
        assertThat(t.lines()).hasSize(3);
        assertThat(t.lines().get(2)).containsEntry("sku", "SKU-C").containsEntry("inTransitQty", 3L)
                .containsEntry("valueMinor", 2_700L);
    }
}
