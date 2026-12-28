package app.mizan.platform.settings;

import static app.mizan.platform.TestSandbox.ACCOUNTANT;
import static app.mizan.platform.TestSandbox.ADMIN;
import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.calendar.BusinessCalendar;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The current entity and its settings (screen 23): calendar, business date and approval matrix; future holidays and
 * display preferences change under optimistic concurrency, past holidays never; the parties list.
 */
@PlatformServicesTest
class SettingsIT {

    private static final String KEEP_PAST_AND_ADD = """
            {"holidays": [
               {"date": "2026-10-06", "nameEn": "Armed Forces Day", "nameAr": "عيد القوات المسلحة"},
               {"date": "2027-01-07", "nameEn": "Coptic Christmas", "nameAr": "عيد الميلاد المجيد"},
               {"date": "2027-02-01", "nameEn": "Company day", "nameAr": "يوم الشركة"}],
             "display": {"numberFormat": "ar-EG", "showArabicNames": true}}
            """;

    @Autowired
    MockMvc mvc;

    @Autowired
    BusinessCalendar calendar;

    @Autowired
    PlatformTransactionManager transactionManager;

    TestSandbox sandbox;

    @BeforeEach
    void sandbox() {
        sandbox = TestSandbox.create(mvc);
    }

    @Test
    void theCurrentEntityComesWithItsCalendarAndApprovalMatrix() throws Exception {
        MvcResult result = mvc.perform(get("/api/entities/current").with(sandbox.as(ACCOUNTANT))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat((String) json(result, "$.entity.code")).isEqualTo("EG01");
        assertThat((String) json(result, "$.entity.id")).isEqualTo(sandbox.entityId().toString());
        assertThat(result.getResponse().getHeader("ETag"))
                .isEqualTo("\"" + json(result, "$.entity.version") + "\"");
        assertThat((String) json(result, "$.businessDate")).isEqualTo("2026-12-02");
        assertThat((List<String>) json(result, "$.calendar.holidays[*].date")).contains("2026-10-06", "2027-01-07");
        assertThat((String) json(result, "$.calendar.verifyNote")).startsWith("Verify per client");
        assertThat((List<String>) json(result, "$.approvalMatrix[*].subjectType"))
                .contains("MATCH", "WRITE_OFF", "GO_LIVE", "ROLE_GRANT");
        assertThat((List<Integer>) json(result,
                "$.approvalMatrix[?(@.subjectType == 'WRITE_OFF')].rules.levels[0].maxAmountMinor"))
                .containsExactly(500000);
        // the app shell's top-level identity members (SPEC 5.1) and the read-only AI flag (ADR-014)
        assertThat((String) json(result, "$.code")).isEqualTo("EG01");
        assertThat((String) json(result, "$.id")).isEqualTo(sandbox.entityId().toString());
        assertThat((String) json(result, "$.functionalCurrency")).isEqualTo("EGP");
        assertThat((String) json(result, "$.timeZone")).isEqualTo("Africa/Cairo");
        assertThat((String) json(result, "$.mode")).isEqualTo("FINANCE_OPS");
        assertThat((String) json(result, "$.nameEn")).isNotBlank();
        assertThat((String) json(result, "$.nameAr")).isNotBlank();
        assertThat((Boolean) json(result, "$.aiEnabled")).isFalse();
    }

    @Test
    void futureHolidaysAndDisplaySettingsChangeUnderIfMatch() throws Exception {
        String etag = mvc.perform(get("/api/entities/current").with(sandbox.as(ADMIN))).andReturn()
                .getResponse().getHeader("ETag");

        MvcResult updated = mvc.perform(update(KEEP_PAST_AND_ADD, etag)).andReturn();

        assertThat(updated.getResponse().getStatus()).isEqualTo(200);
        List<String> holidays = json(updated, "$.calendar.holidays[*].date");
        assertThat(holidays).contains("2026-06-30", "2026-10-06", "2027-01-07", "2027-02-01")
                .doesNotContain("2027-01-25");
        assertThat((String) json(updated, "$.entity.settings.display.numberFormat")).isEqualTo("ar-EG");
        assertThat(updated.getResponse().getHeader("ETag")).isNotEqualTo(etag);
        boolean businessDay = asSystem(new TransactionTemplate(transactionManager), sandbox.tenantId(),
                status -> calendar.isBusinessDay(sandbox.entityId(), LocalDate.parse("2027-02-01")));
        assertThat(businessDay).isFalse();
        assertThat(owner().sql("""
                        select count(*) from audit_event
                        where tenant_id = :t and action = 'entity.settings_updated' and entity_id = :e
                        """).param("t", sandbox.tenantId()).param("e", sandbox.entityId())
                .query(Long.class).single()).isEqualTo(1);

        MvcResult stale = mvc.perform(update(KEEP_PAST_AND_ADD, etag)).andReturn();
        assertThat(stale.getResponse().getStatus()).isEqualTo(412);
        assertThat((String) json(stale, "$.code")).isEqualTo("stale_version");

        MvcResult noIfMatch = mvc.perform(update(KEEP_PAST_AND_ADD, null)).andReturn();
        assertThat(noIfMatch.getResponse().getStatus()).isEqualTo(428);
    }

    @Test
    void pastHolidaysNeverChange() throws Exception {
        String etag = mvc.perform(get("/api/entities/current").with(sandbox.as(ADMIN))).andReturn()
                .getResponse().getHeader("ETag");

        MvcResult renamed = mvc.perform(update("""
                {"holidays": [{"date": "2026-10-06", "nameEn": "Renamed", "nameAr": "Renamed"}]}
                """, etag)).andReturn();
        MvcResult added = mvc.perform(update("""
                {"holidays": [{"date": "2026-12-01", "nameEn": "Yesterday", "nameAr": "Yesterday"}]}
                """, etag)).andReturn();

        assertThat(renamed.getResponse().getStatus()).isEqualTo(422);
        assertThat((String) json(renamed, "$.code")).isEqualTo("holiday_in_past");
        assertThat(added.getResponse().getStatus()).isEqualTo(422);
        assertThat((String) json(added, "$.businessDate")).isEqualTo("2026-12-02");
    }

    @Test
    void invalidUpdatesAreRefused() throws Exception {
        String etag = mvc.perform(get("/api/entities/current").with(sandbox.as(ADMIN))).andReturn()
                .getResponse().getHeader("ETag");

        MvcResult duplicate = mvc.perform(update("""
                {"holidays": [{"date": "2027-02-01", "nameEn": "A", "nameAr": "A"},
                              {"date": "2027-02-01", "nameEn": "B", "nameAr": "B"}]}
                """, etag)).andReturn();
        MvcResult display = mvc.perform(update("{\"display\": [1, 2]}", etag)).andReturn();
        MvcResult forbidden = mvc.perform(put("/api/entities/{id}/settings", sandbox.entityId())
                .contentType(MediaType.APPLICATION_JSON).content("{}").header("If-Match", etag)
                .with(sandbox.as(ACCOUNTANT)).with(xsrf())).andReturn();

        assertThat(duplicate.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) json(duplicate, "$.code")).isEqualTo("duplicate_holiday");
        assertThat(display.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) json(display, "$.code")).isEqualTo("invalid_display_settings");
        assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void partiesAreListedByKind() throws Exception {
        MvcResult providers = mvc.perform(get("/api/parties").param("kind", "PROVIDER")
                .with(sandbox.as(ACCOUNTANT))).andReturn();
        MvcResult all = mvc.perform(get("/api/parties").with(sandbox.as(ACCOUNTANT))).andReturn();
        MvcResult anonymous = mvc.perform(get("/api/parties")).andReturn();

        assertThat(providers.getResponse().getStatus()).isEqualTo(200);
        assertThat((List<String>) json(providers, "$.items[*].kind")).isNotEmpty().containsOnly("PROVIDER");
        assertThat((List<String>) json(providers, "$.items[*].code")).contains("SWIFT", "NILE");
        assertThat((List<String>) json(all, "$.items[*].kind")).contains("PROVIDER", "BANK");
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
    }

    private MockHttpServletRequestBuilder update(String body, String ifMatch) {
        MockHttpServletRequestBuilder request = put("/api/entities/{id}/settings", sandbox.entityId())
                .contentType(MediaType.APPLICATION_JSON).content(body)
                .with(sandbox.as(ADMIN, "admin:settings")).with(xsrf());
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return request;
    }
}
