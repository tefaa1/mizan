package app.mizan.platform.time;

import static app.mizan.platform.tenancy.TestTenants.SEED_TENANT;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.events.RecordingSink;
import app.mizan.platform.events.Subscription;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.tenancy.TenantNotBoundException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The business date: AppClock, the demo clock endpoints and platform_advance_business_days. */
@PlatformDataTest
class BusinessClockIT {

    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");
    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 12, 2);

    @Autowired
    AppClock clock;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MockMvc mvc;

    @Autowired
    EventHub hub;

    @Autowired
    JsonMapper json;

    @Autowired
    BusinessCalendar calendar;

    @Autowired
    PlatformTransactionManager transactionManager;

    UUID tenant;
    UUID entity;
    UUID user;

    @BeforeEach
    void setUp() {
        tenant = createTenant("Clock sandbox", "SANDBOX", "{}");
        entity = createEntity(tenant, "EG01");
        user = createUser(tenant, "admin", "Adel Admin");
    }

    @Test
    void todayIsTheTenantsBusinessDateAndInstantIsRealTime() {
        assertThat(as(tenant, clock::today)).isEqualTo(WEDNESDAY);
        assertThat(as(tenant, clock::zone)).isEqualTo(CAIRO);
        assertThat(clock.instant()).isCloseTo(Instant.now(), within(1, ChronoUnit.SECONDS));
        assertThat(as(tenant, clock::instant)).isCloseTo(Instant.now(), within(1, ChronoUnit.SECONDS));

        assertThatThrownBy(clock::today).isInstanceOf(TenantNotBoundException.class);
        assertThat(clock.zone()).as("no tenant: the default zone").isEqualTo(CAIRO);
    }

    @Test
    void theZoneIsThePrimaryEntitysZone() {
        UUID riyadh = createTenant("Riyadh", "REAL", "{}");
        UUID ksa = createEntity(riyadh, "SA01");
        owner().sql("update legal_entity set time_zone = 'Asia/Riyadh', country_pack = 'KSA' where id = :id")
                .param("id", ksa).update();

        assertThat(as(riyadh, clock::zone)).isEqualTo(ZoneId.of("Asia/Riyadh"));
    }

    @Test
    void theClockEndpointReportsTheBusinessDate() throws Exception {
        mvc.perform(get("/api/demo/clock").with(session(tenant, user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asOfDate").value("2026-12-02"))
                .andExpect(jsonPath("$.entityTimeZone").value("Africa/Cairo"))
                .andExpect(jsonPath("$.nextBusinessDay").value("2026-12-03"));
    }

    @Test
    void theNextBusinessDaySkipsTheWeekend() throws Exception {
        owner().sql("update tenant set as_of_date = date '2026-12-03' where id = :t").param("t", tenant).update();
        evict(tenant);

        mvc.perform(get("/api/demo/clock").with(session(tenant, user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asOfDate").value("2026-12-03"))
                .andExpect(jsonPath("$.nextBusinessDay").value("2026-12-06"));
    }

    @Test
    void advancingMovesByBusinessDaysAuditsEnqueuesAndNotifies() throws Exception {
        RecordingSink sink = new RecordingSink();
        Subscription subscription = hub.subscribe(tenant, List.of(ClockAdvanceService.TOPIC), sink);
        try {
            sink.awaitEvent("clock.snapshot");

            // Wed 2026-12-02 + 2 business days: Thu 12-03, then (Fri and Sat are the weekend) Sun 12-06
            mvc.perform(post("/api/demo/clock/advance").with(session(tenant, user, "demo:clock")).with(xsrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": 2}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.asOfDate").value("2026-12-06"))
                    .andExpect(jsonPath("$.nextBusinessDay").value("2026-12-07"));

            mvc.perform(get("/api/demo/clock").with(session(tenant, user)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.asOfDate").value("2026-12-06"));
            assertThat(as(tenant, clock::today)).isEqualTo(LocalDate.of(2026, 12, 6));

            JsonNode changed = json.readTree(sink.awaitEvent(ClockAdvanceService.CHANGED_EVENT).data());
            assertThat(changed.get("asOfDate").asString()).isEqualTo("2026-12-06");

            assertThat(owner().sql("""
                            select count(*) from audit_event
                            where tenant_id = :t and action = 'demo.clock_advanced' and actor_user_id = :u
                              and data ->> 'from' = '2026-12-02' and data ->> 'to' = '2026-12-06'
                              and (data ->> 'businessDays')::int = 2 and correlation_id is not null
                            """)
                    .param("t", tenant).param("u", user).query(Long.class).single()).isEqualTo(1);
            assertThat(owner().sql("select at from audit_event where tenant_id = :t and action = 'demo.clock_advanced'")
                    .param("t", tenant).query(OffsetDateTime.class).single().toInstant())
                    .as("the audit trail keeps real time, whatever the business date says")
                    .isCloseTo(Instant.now(), within(5, ChronoUnit.SECONDS));

            String payload = owner().sql("""
                            select payload::text from work_item
                            where tenant_id = :t and type = 'platform.clock-advanced' and status = 'READY'
                            """)
                    .param("t", tenant).query(String.class).single();
            assertThat(json.readTree(payload).get("from").asString()).isEqualTo("2026-12-02");
            assertThat(json.readTree(payload).get("to").asString()).isEqualTo("2026-12-06");
        } finally {
            subscription.close();
        }
    }

    /**
     * Fix SEC-5: a session carries the grants valid when it was issued, so moving the business date past the start or
     * the end of a grant revokes its user's sessions; users whose grants do not change keep theirs.
     */
    @Test
    void advancingPastTheStartOrEndOfAGrantRevokesItsUsersSessions() throws Exception {
        UUID ending = createUser(tenant, "auditor", "Aya Auditor");
        UUID starting = createUser(tenant, "analyst", "Amr Analyst");
        UUID steady = createUser(tenant, "owner", "Omar Owner");
        grant(ending, "auditor", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 3));
        grant(starting, "analyst", LocalDate.of(2026, 12, 6), null);
        grant(steady, "owner", LocalDate.of(2026, 1, 1), LocalDate.of(2027, 6, 30));
        Map<UUID, Integer> before = Map.of(ending, version(ending), starting, version(starting), steady,
                version(steady), user, version(user));

        // Wed 2026-12-02 + 2 business days = Sun 12-06: the auditor's last day (12-03) passes, the analyst's first comes
        mvc.perform(post("/api/demo/clock/advance").with(session(tenant, user, "demo:clock")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": 2}"))
                .andExpect(status().isOk());

        assertThat(version(ending)).isEqualTo(before.get(ending) + 1);
        assertThat(version(starting)).isEqualTo(before.get(starting) + 1);
        assertThat(version(steady)).isEqualTo(before.get(steady));
        assertThat(version(user)).isEqualTo(before.get(user));
    }

    private void grant(UUID userId, String role, LocalDate from, LocalDate to) {
        owner().sql("""
                        insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, valid_to, granted_by,
                                                state, created_at)
                        values (gen_random_uuid(), :t, :u, :role, null, cast(:from as date), cast(:to as date), :by,
                                'ACTIVE', now())
                        """)
                .param("t", tenant).param("u", userId).param("role", role).param("by", user)
                .param("from", from).param("to", to)
                .update();
    }

    private int version(UUID userId) {
        return owner().sql("select session_version from app_user where id = :id").param("id", userId)
                .query(Integer.class).single();
    }

    @Test
    void theClockAdvancedJobCallsEveryListenerWithTheTenantAndItsEntitiesBound() throws Exception {
        List<String> calls = new ArrayList<>();
        ClockAdvanceListener first = (tenantId, from, to) ->
                calls.add("first " + tenantId + " " + from + ".." + to + " " + EntityScope.current());
        ClockAdvanceListener second = (tenantId, from, to) -> calls.add("second " + from + ".." + to);
        StaticListableBeanFactory listeners = new StaticListableBeanFactory(Map.of("first", first, "second", second));
        ClockAdvancedJobHandler handler = new ClockAdvancedJobHandler(listeners.getBeanProvider(ClockAdvanceListener.class));
        JsonNode payload = json.readTree("{\"from\": \"2026-12-02\", \"to\": \"2026-12-06\"}");

        EntityScope.runWithAll(tenant, () -> {
            try {
                handler.handle(payload);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        assertThat(handler.type()).isEqualTo("platform.clock-advanced");
        assertThat(calls).containsExactlyInAnyOrder(
                "first " + tenant + " 2026-12-02..2026-12-06 " + List.of(entity),
                "second 2026-12-02..2026-12-06");
    }

    @Test
    void onlyASandboxsBusinessDateCanMove() throws Exception {
        UUID real = createTenant("Real customer", "REAL", "{}");
        createEntity(real, "EG01");
        UUID realAdmin = createUser(real, "admin", "Rami Real");

        mvc.perform(post("/api/demo/clock/advance").with(session(real, realAdmin, "demo:clock")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": 1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_a_sandbox"));
        UUID seedAdmin = UUID.fromString("00000000-0000-0000-0002-000000000007");
        mvc.perform(post("/api/demo/clock/advance").with(session(SEED_TENANT, seedAdmin, "demo:clock")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": 1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_a_sandbox"));

        assertThat(owner().sql("select as_of_date from tenant where id = :t").param("t", SEED_TENANT)
                .query(LocalDate.class).single()).isEqualTo(WEDNESDAY);
        assertThat(owner().sql("select count(*) from audit_event where tenant_id = :t").param("t", real)
                .query(Long.class).single()).isZero();
    }

    @Test
    void aSandboxWithoutAPrimaryEntityHasNoCalendar() throws Exception {
        UUID bare = createTenant("Bare sandbox", "SANDBOX", "{}");
        UUID bareAdmin = createUser(bare, "admin", "Basma Bare");

        mvc.perform(post("/api/demo/clock/advance").with(session(bare, bareAdmin, "demo:clock")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": 1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("no_primary_entity"));
    }

    @Test
    void advancingRequiresThePermissionAndOneToThirtyBusinessDays() throws Exception {
        mvc.perform(post("/api/demo/clock/advance").with(session(tenant, user, "demo:reset")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": 1}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        for (String body : List.of("{\"businessDays\": 0}", "{\"businessDays\": 31}", "{}")) {
            mvc.perform(post("/api/demo/clock/advance").with(session(tenant, user, "demo:clock")).with(xsrf())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("validation_failed"))
                    .andExpect(jsonPath("$.errors[0].field").value("businessDays"));
        }
        mvc.perform(post("/api/demo/clock/advance").with(session(tenant, user, "demo:clock")).with(xsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessDays\": "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("malformed_request"));

        assertThat(owner().sql("select as_of_date from tenant where id = :t").param("t", tenant)
                .query(LocalDate.class).single()).isEqualTo(WEDNESDAY);
    }

    @Test
    void theSqlFunctionChecksTheBoundTenantAndTheRange() {
        UUID other = createTenant("Other sandbox", "SANDBOX", "{}");
        createEntity(other, "EG01");
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThat(sqlStateOf(() -> inTenant(tx, tenant, status -> advance(other, 1)))).isEqualTo("42501");
        assertThat(sqlStateOf(() -> inTenant(tx, tenant, status -> advance(tenant, 0)))).isEqualTo("22023");
        assertThat(sqlStateOf(() -> inTenant(tx, tenant, status -> advance(tenant, 31)))).isEqualTo("22023");
        assertThat(sqlStateOf(() -> tx.execute(status -> advance(tenant, 1)))).as("no tenant bound").isEqualTo("42501");

        LocalDate moved = inTenant(tx, tenant, status -> advance(tenant, 5));
        // Thu 3, Sun 6, Mon 7, Tue 8, Wed 9
        assertThat(moved).isEqualTo(LocalDate.of(2026, 12, 9));
        assertThat(owner().sql("select as_of_date from tenant where id = :t").param("t", other)
                .query(LocalDate.class).single()).isEqualTo(WEDNESDAY);
    }

    @Test
    void cachedClocksAreReloadedAfterTheirTimeToLive() {
        Instant fixed = Instant.parse("2026-03-01T08:00:00Z");
        TenantAppClock shortCache = new TenantAppClock(jdbc, transactionManager, calendar,
                Clock.fixed(fixed, ZoneOffset.UTC), Duration.ofSeconds(1), CAIRO);
        assertThat(as(tenant, shortCache::today)).isEqualTo(WEDNESDAY);

        owner().sql("update tenant set as_of_date = date '2026-12-10' where id = :t").param("t", tenant).update();

        assertThat(as(tenant, shortCache::today)).as("still cached").isEqualTo(WEDNESDAY);
        await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(50))
                .until(() -> as(tenant, shortCache::today).equals(LocalDate.of(2026, 12, 10)));
        assertThat(shortCache.instant()).isEqualTo(fixed);
    }

    @Test
    void theClockEndpointNeedsASession() throws Exception {
        mvc.perform(get("/api/demo/clock"))
                .andExpect(status().isUnauthorized());
    }

    private LocalDate advance(UUID target, int days) {
        return jdbc.sql("select new_date from platform_advance_business_days(:target, :days)")
                .param("target", target)
                .param("days", days)
                .query(LocalDate.class)
                .single();
    }

    private void evict(UUID tenantId) {
        ((TenantAppClock) clock).evict(tenantId);
    }

    private static String sqlStateOf(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof SQLException sql) {
                    return sql.getSQLState();
                }
            }
            throw e;
        }
        throw new AssertionError("expected a database error");
    }

    private static <T> T as(UUID tenantId, Callable<T> work) {
        try {
            return TenantContext.callAs(tenantId, work);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
