package app.mizan.ledger.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.ledger.PeriodKind;
import app.mizan.ledger.PeriodStatus;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The period router (docs/spec/ledger.md 9.5). */
class PeriodRouterTest {

    final Period opening = new Period(UUID.randomUUID(), "OPENING", PeriodKind.OPENING, PeriodStatus.OPEN,
            LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 2026);
    final List<YearMonth> created = new ArrayList<>();

    Period month(String code, PeriodStatus status) {
        YearMonth m = YearMonth.parse(code);
        return new Period(UUID.randomUUID(), code, PeriodKind.REGULAR, status, m.atDay(1), m.atEndOfMonth(),
                m.getYear());
    }

    PeriodRouter router(Period... periods) {
        return new PeriodRouter(List.of(periods), m -> {
            created.add(m);
            return new Period(UUID.randomUUID(), m.toString(), PeriodKind.REGULAR, PeriodStatus.OPEN, m.atDay(1),
                    m.atEndOfMonth(), m.getYear());
        });
    }

    @Test
    void anOpenMonthTakesItsOwnDates() {
        Period nov = month("2026-11", PeriodStatus.OPEN);
        PeriodRouter.Route route = router(opening, nov).route(LocalDate.of(2026, 11, 5));
        assertThat(route.period()).isEqualTo(nov);
        assertThat(route.late()).isFalse();
    }

    @Test
    void aClosedMonthRoutesLateToTheNextOpenOne() {
        Period nov = month("2026-11", PeriodStatus.CLOSED);
        Period dec = month("2026-12", PeriodStatus.OPEN);
        PeriodRouter.Route route = router(opening, nov, dec).route(LocalDate.of(2026, 11, 5));
        assertThat(route.period()).isEqualTo(dec);
        assertThat(route.late()).isTrue();
        assertThat(route.originalPeriodId()).isEqualTo(nov.id());
        PeriodRouter.Route soft = router(opening, month("2026-11", PeriodStatus.SOFT_CLOSED), dec)
                .route(LocalDate.of(2026, 11, 5));
        assertThat(soft.late()).isTrue();
    }

    @Test
    void preCutOverDatesGoToTheFirstOpenRegularMonthNeverToOpening() {
        Period nov = month("2026-11", PeriodStatus.OPEN);
        PeriodRouter.Route route = router(opening, nov).route(LocalDate.of(2026, 10, 15));
        assertThat(route.period()).isEqualTo(nov);
        assertThat(route.late()).isTrue();
        assertThat(route.originalPeriodId()).isEqualTo(opening.id());
        PeriodRouter.Route older = router(opening, nov).route(LocalDate.of(2026, 9, 1));
        assertThat(older.period()).isEqualTo(nov);
        assertThat(older.originalPeriodId()).isNull();
    }

    @Test
    void futureMonthsAreCreated() {
        Period nov = month("2026-11", PeriodStatus.OPEN);
        PeriodRouter.Route route = router(opening, nov).route(LocalDate.of(2027, 1, 3));
        assertThat(created).containsExactly(YearMonth.of(2026, 12), YearMonth.of(2027, 1));
        assertThat(route.period().code()).isEqualTo("2027-01");
        assertThat(route.late()).isFalse();
    }

    @Test
    void theGoLiveJournalBooksIntoAnOpenOpeningPeriod() {
        assertThat(router(opening, month("2026-11", PeriodStatus.OPEN)).routeOpening().period()).isEqualTo(opening);
        Period closed = new Period(opening.id(), "OPENING", PeriodKind.OPENING, PeriodStatus.CLOSED,
                opening.startDate(), opening.endDate(), 2026);
        assertThatThrownBy(() -> router(closed).routeOpening()).isInstanceOf(PostingException.class)
                .hasMessageContaining("CLOSED");
    }
}
