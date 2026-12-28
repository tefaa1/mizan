package app.mizan.platform.calendar;

import static app.mizan.platform.tenancy.TestTenants.SEED_CALENDAR;
import static app.mizan.platform.tenancy.TestTenants.SEED_ENTITY;
import static app.mizan.platform.tenancy.TestTenants.SEED_TENANT;
import static app.mizan.platform.tenancy.TestTenants.createCalendar;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.tenancy.TenantNotBoundException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The Java business calendar ({@link CalendarRules}, read through {@link BusinessCalendar}) and its SQL twins
 * ({@code platform_is_business_day}, {@code platform_add_business_days}, {@code platform_business_days_between}) agree
 * on every day of 2026 and 2027 of the seed's Egyptian calendar.
 */
@PlatformDataTest
class BusinessCalendarIT {

    static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    static final LocalDate TO = LocalDate.of(2027, 12, 31);

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    BusinessCalendar calendar;

    record SqlDay(LocalDate day, int n, boolean business, LocalDate added, LocalDate other, int between) {
    }

    @Test
    void javaAndSqlAgreeOnEveryDayOfTwoYears() throws Exception {
        CalendarRules rules = TenantContext.callAs(SEED_TENANT, () -> calendar.forCalendar(SEED_CALENDAR));
        List<SqlDay> sql = inTenant(new TransactionTemplate(transactionManager), SEED_TENANT, status -> jdbc.sql("""
                        select d.day, n.n,
                               platform_is_business_day(:calendar, d.day) as business,
                               platform_add_business_days(:calendar, d.day, n.n) as added,
                               d.day + 3 * n.n as other,
                               platform_business_days_between(:calendar, d.day, d.day + 3 * n.n) as days_between
                        -- date arithmetic, not a timestamptz series: the session time zone is that of the JVM, and
                        -- daylight saving time in Egypt starts at midnight
                        from generate_series(0, cast(:to as date) - cast(:from as date)) as g(i)
                        cross join lateral (select cast(:from as date) + g.i as day) as d
                        cross join generate_series(-5, 5) as n(n)
                        order by 1, 2
                        """)
                .param("calendar", SEED_CALENDAR).param("from", FROM).param("to", TO)
                .query((rs, row) -> new SqlDay(rs.getObject("day", LocalDate.class), rs.getInt("n"),
                        rs.getBoolean("business"), rs.getObject("added", LocalDate.class),
                        rs.getObject("other", LocalDate.class), rs.getInt("days_between")))
                .list());

        List<String> mismatches = new ArrayList<>();
        for (SqlDay day : sql) {
            if (rules.isBusinessDay(day.day()) != day.business()) {
                mismatches.add(day.day() + " business day: java " + !day.business() + ", sql " + day.business());
            }
            LocalDate added = rules.addBusinessDays(day.day(), day.n());
            if (!added.equals(day.added())) {
                mismatches.add(day.day() + " + " + day.n() + ": java " + added + ", sql " + day.added());
            }
            int between = rules.businessDaysBetween(day.day(), day.other());
            if (between != day.between()) {
                mismatches.add(day.day() + " .. " + day.other() + ": java " + between + ", sql " + day.between());
            }
        }

        assertThat(sql).hasSize(730 * 11);
        assertThat(mismatches).isEmpty();
    }

    @Test
    void theSeedsEgyptianCalendarHasAFridaySaturdayWeekendAndItsHolidays() throws Exception {
        CalendarRules rules = TenantContext.callAs(SEED_TENANT, () -> calendar.forEntity(SEED_ENTITY));
        UUID entityCalendar = inTenant(new TransactionTemplate(transactionManager), SEED_TENANT, status -> jdbc
                .sql("select platform_entity_calendar(:entity)").param("entity", SEED_ENTITY)
                .query(UUID.class).single());

        assertThat(rules.calendarId()).isEqualTo(SEED_CALENDAR).isEqualTo(entityCalendar);
        assertThat(rules.code()).isEqualTo("EG");
        assertThat(rules.weekendDays()).containsExactlyInAnyOrder(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY);
        assertThat(rules.holidays()).contains(LocalDate.of(2026, 10, 6), LocalDate.of(2027, 1, 7));
        // the demo's business date, a Wednesday: Thursday, then Sunday after the weekend
        LocalDate asOf = LocalDate.of(2026, 12, 2);
        assertThat(rules.nextBusinessDay(asOf)).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(rules.addBusinessDays(asOf, 2)).isEqualTo(LocalDate.of(2026, 12, 6));
        assertThat(rules.addBusinessDays(LocalDate.of(2026, 12, 6), -2)).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(rules.businessDaysBetween(asOf, LocalDate.of(2026, 12, 9))).isEqualTo(5);
        assertThat(rules.isBusinessDay(LocalDate.of(2026, 10, 6))).as("Armed Forces Day").isFalse();
        assertThat(TenantContext.callAs(SEED_TENANT, () -> calendar.addBusinessDays(SEED_ENTITY, asOf, 5)))
                .isEqualTo(LocalDate.of(2026, 12, 9));
    }

    @Test
    void calendarsAreTenantScoped() throws Exception {
        UUID tenant = createTenant("REAL");
        UUID own = createCalendar(tenant, "KSA");

        CalendarRules rules = TenantContext.callAs(tenant, () -> calendar.forCalendar(own));
        assertThat(rules.code()).isEqualTo("KSA");
        assertThatThrownBy(() -> TenantContext.callAs(tenant, () -> calendar.forCalendar(SEED_CALENDAR)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> calendar.forCalendar(own)).as("no tenant bound")
                .isInstanceOf(TenantNotBoundException.class);
        assertThatThrownBy(() -> inTenant(new TransactionTemplate(transactionManager), tenant, status -> jdbc
                .sql("select platform_is_business_day(:calendar, current_date)").param("calendar", SEED_CALENDAR)
                .query(Boolean.class).single()))
                .as("another tenant's calendar does not exist for SQL either")
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("P0002"));
    }
}
