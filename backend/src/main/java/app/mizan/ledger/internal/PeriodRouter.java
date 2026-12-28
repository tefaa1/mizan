package app.mizan.ledger.internal;

import app.mizan.ledger.PeriodKind;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Decides the period a journal books into (docs/spec/ledger.md 9.5): the OPENING period for the go-live journal; else
 * the REGULAR month of the document date when it accepts event postings; else the first later REGULAR month that does
 * ({@code late = true}, original = the date's period, the OPENING period for pre-cut-over dates). Missing months after
 * the last one are created through {@code creator}. Pure apart from the creator; one instance per entity and batch.
 */
final class PeriodRouter {

    /** Where a journal books. */
    record Route(Period period, boolean late, UUID originalPeriodId) {
    }

    private final List<Period> periods;
    private final Function<YearMonth, Period> creator;

    PeriodRouter(List<Period> periods, Function<YearMonth, Period> creator) {
        this.periods = new ArrayList<>(periods);
        this.periods.sort(Comparator.comparing(Period::startDate));
        this.creator = Objects.requireNonNull(creator, "creator");
    }

    List<Period> periods() {
        return List.copyOf(periods);
    }

    Optional<Period> opening() {
        return periods.stream().filter(p -> p.kind() == PeriodKind.OPENING).findFirst();
    }

    /** The OPENING period for the go-live journal; it must accept postings. */
    Route routeOpening() {
        Period opening = opening().orElseThrow(
                () -> new PostingException("period_not_found", "the entity has no OPENING period"));
        if (!opening.acceptsEvents()) {
            throw new PostingException("period_closed", "the OPENING period is " + opening.status());
        }
        return new Route(opening, false, null);
    }

    /** The period of an event journal dated {@code date}. */
    Route route(LocalDate date) {
        Optional<Period> own = regularContaining(date);
        if (own.isEmpty()) {
            Optional<Period> lastRegular = lastRegular();
            Optional<Period> opening = opening();
            boolean beforeBooks = opening.map(o -> !date.isAfter(o.endDate())).orElse(false)
                    || lastRegular.map(l -> date.isBefore(firstRegular().orElseThrow().startDate())).orElse(false);
            if (beforeBooks) {
                UUID original = opening.filter(o -> o.contains(date)).map(Period::id).orElse(null);
                return new Route(firstAcceptingAfter(opening.map(Period::endDate).orElse(date.minusDays(1))), true,
                        original);
            }
            YearMonth from = lastRegular.map(l -> YearMonth.from(l.startDate()).plusMonths(1))
                    .orElse(YearMonth.from(date));
            for (YearMonth m = from; !m.isAfter(YearMonth.from(date)); m = m.plusMonths(1)) {
                add(creator.apply(m));
            }
            own = regularContaining(date);
            if (own.isEmpty()) {
                add(creator.apply(YearMonth.from(date)));
                own = regularContaining(date);
            }
        }
        Period period = own.orElseThrow();
        if (period.acceptsEvents()) {
            return new Route(period, false, null);
        }
        return new Route(firstAcceptingAfter(period.endDate()), true, period.id());
    }

    /**
     * The period of an ADJUSTMENT journal (r2b 11.1): the REGULAR period of its date when it is OPEN, SOFT_CLOSED or
     * REOPENED (created when missing); never routed late; {@code period_closed} when that period is CLOSED.
     */
    Route routeAdjustment(LocalDate date) {
        Optional<Period> own = regularContaining(date);
        if (own.isEmpty()) {
            Route route = route(date);
            if (route.late()) {
                throw new PostingException("period_not_found", "no REGULAR period covers " + date);
            }
            return route;
        }
        Period period = own.get();
        if (period.status() == app.mizan.ledger.PeriodStatus.CLOSED) {
            throw new PostingException("period_closed", "the period " + period.code() + " is CLOSED");
        }
        return new Route(period, false, null);
    }

    /** The first REGULAR period starting after {@code after} that accepts event postings, created when none does. */
    private Period firstAcceptingAfter(LocalDate after) {
        for (Period p : periods) {
            if (p.kind() == PeriodKind.REGULAR && p.startDate().isAfter(after) && p.acceptsEvents()) {
                return p;
            }
        }
        YearMonth next = lastRegular().map(l -> YearMonth.from(l.startDate()).plusMonths(1))
                .orElse(YearMonth.from(after.plusDays(1)));
        Period created = creator.apply(next);
        add(created);
        if (!created.acceptsEvents()) {
            throw new PostingException("period_closed", "no open period after " + after);
        }
        return created;
    }

    private void add(Period p) {
        if (periods.stream().noneMatch(existing -> existing.id().equals(p.id()))) {
            periods.add(p);
            periods.sort(Comparator.comparing(Period::startDate));
        }
    }

    private Optional<Period> regularContaining(LocalDate date) {
        return periods.stream().filter(p -> p.kind() == PeriodKind.REGULAR && p.contains(date)).findFirst();
    }

    private Optional<Period> lastRegular() {
        return periods.stream().filter(p -> p.kind() == PeriodKind.REGULAR).reduce((a, b) -> b);
    }

    private Optional<Period> firstRegular() {
        return periods.stream().filter(p -> p.kind() == PeriodKind.REGULAR).findFirst();
    }
}
