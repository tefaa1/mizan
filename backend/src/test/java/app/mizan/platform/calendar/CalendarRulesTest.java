package app.mizan.platform.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CalendarRulesTest {

    /** Friday and Saturday weekend; Armed Forces Day 2026-10-06 (a Tuesday) and 2026-12-10 (a Thursday) as holidays. */
    static final CalendarRules EG = CalendarRules.of(null, "EG", List.of(5, 6),
            List.of(LocalDate.of(2026, 10, 6), LocalDate.of(2026, 12, 10)));

    static final LocalDate WEDNESDAY = LocalDate.of(2026, 12, 2);
    static final LocalDate THURSDAY = LocalDate.of(2026, 12, 3);
    static final LocalDate FRIDAY = LocalDate.of(2026, 12, 4);
    static final LocalDate SATURDAY = LocalDate.of(2026, 12, 5);
    static final LocalDate SUNDAY = LocalDate.of(2026, 12, 6);

    @Test
    void weekendsAndHolidaysAreNotBusinessDays() {
        assertThat(EG.weekendDays()).containsExactlyInAnyOrder(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY);
        assertThat(EG.isBusinessDay(WEDNESDAY)).isTrue();
        assertThat(EG.isBusinessDay(FRIDAY)).isFalse();
        assertThat(EG.isBusinessDay(SATURDAY)).isFalse();
        assertThat(EG.isBusinessDay(SUNDAY)).isTrue();
        assertThat(EG.isBusinessDay(LocalDate.of(2026, 10, 6))).isFalse();
        assertThat(EG.isBusinessDay(LocalDate.of(2026, 12, 10))).isFalse();
    }

    @Test
    void addingSkipsWeekendsAndHolidaysInBothDirections() {
        assertThat(EG.addBusinessDays(WEDNESDAY, 1)).isEqualTo(THURSDAY);
        assertThat(EG.addBusinessDays(WEDNESDAY, 2)).isEqualTo(SUNDAY);
        assertThat(EG.addBusinessDays(WEDNESDAY, 5)).isEqualTo(LocalDate.of(2026, 12, 9));
        // Thursday 10 December is a holiday, then the weekend
        assertThat(EG.addBusinessDays(WEDNESDAY, 6)).isEqualTo(LocalDate.of(2026, 12, 13));
        assertThat(EG.addBusinessDays(SUNDAY, -1)).isEqualTo(THURSDAY);
        assertThat(EG.addBusinessDays(SATURDAY, -1)).isEqualTo(THURSDAY);
        assertThat(EG.addBusinessDays(FRIDAY, 1)).isEqualTo(SUNDAY);
        assertThat(EG.nextBusinessDay(THURSDAY)).isEqualTo(SUNDAY);
        assertThat(EG.nextBusinessDay(LocalDate.of(2026, 12, 9))).isEqualTo(LocalDate.of(2026, 12, 13));
    }

    @Test
    void addingZeroKeepsTheDateEvenOnAWeekend() {
        assertThat(EG.addBusinessDays(FRIDAY, 0)).isEqualTo(FRIDAY);
        assertThat(EG.addBusinessDays(WEDNESDAY, 0)).isEqualTo(WEDNESDAY);
    }

    @Test
    void countingExcludesTheStartIncludesTheEndAndIsAntisymmetric() {
        assertThat(EG.businessDaysBetween(WEDNESDAY, WEDNESDAY)).isZero();
        assertThat(EG.businessDaysBetween(WEDNESDAY, THURSDAY)).isEqualTo(1);
        assertThat(EG.businessDaysBetween(THURSDAY, SATURDAY)).isZero();
        assertThat(EG.businessDaysBetween(THURSDAY, SUNDAY)).isEqualTo(1);
        assertThat(EG.businessDaysBetween(WEDNESDAY, LocalDate.of(2026, 12, 13))).isEqualTo(6);
        assertThat(EG.businessDaysBetween(SUNDAY, WEDNESDAY)).isEqualTo(-2);
        for (LocalDate a = LocalDate.of(2026, 11, 25); a.isBefore(LocalDate.of(2026, 12, 20)); a = a.plusDays(1)) {
            for (LocalDate b = LocalDate.of(2026, 11, 25); b.isBefore(LocalDate.of(2026, 12, 20)); b = b.plusDays(1)) {
                assertThat(EG.businessDaysBetween(a, b)).isEqualTo(-EG.businessDaysBetween(b, a));
                if (EG.isBusinessDay(b) && (b.isAfter(a) || EG.isBusinessDay(a))) {
                    assertThat(EG.addBusinessDays(a, EG.businessDaysBetween(a, b))).as("%s -> %s", a, b).isEqualTo(b);
                }
            }
        }
    }

    @Test
    void aCalendarNeedsAWorkingDay() {
        assertThatThrownBy(() -> CalendarRules.of(null, "NONE", List.of(1, 2, 3, 4, 5, 6, 7), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CalendarRules.of(null, "BAD", List.of(8), List.of()))
                .isInstanceOf(java.time.DateTimeException.class);
        assertThat(CalendarRules.of(null, "OPEN", List.of(), List.of()).isBusinessDay(FRIDAY)).isTrue();
        assertThat(new CalendarRules(null, "X", Set.of(DayOfWeek.SUNDAY), Set.of()).isBusinessDay(SUNDAY)).isFalse();
        assertThatThrownBy(() -> EG.isBusinessDay(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void theRulesAreImmutableValues() {
        CalendarRules same = CalendarRules.of(null, "EG", List.of(6, 5),
                List.of(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 10, 6)));

        assertThat(same).isEqualTo(EG);
        assertThatThrownBy(() -> EG.holidays().add(WEDNESDAY)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> EG.weekendDays().add(DayOfWeek.MONDAY))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
