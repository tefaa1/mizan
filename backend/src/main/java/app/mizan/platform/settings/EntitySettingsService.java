package app.mizan.platform.settings;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.sql.Array;
import java.sql.Date;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The settings screen (23): the current entity with its calendar and approval matrix, and the two editable settings
 * of release 1, future holidays and display preferences. Optimistic concurrency on {@code legal_entity.version}.
 */
@Service
class EntitySettingsService {

    private final JdbcClient jdbc;
    private final EntityContext entityContext;
    private final LegalEntities entities;
    private final BusinessCalendar calendars;
    private final AppClock clock;
    private final AuditLog audit;
    private final JsonMapper json;
    private final app.mizan.platform.security.UserGrants grants;

    EntitySettingsService(JdbcClient jdbc, EntityContext entityContext, LegalEntities entities,
            BusinessCalendar calendars, AppClock clock, AuditLog audit, JsonMapper json,
            app.mizan.platform.security.UserGrants grants) {
        this.grants = grants;
        this.jdbc = jdbc;
        this.entityContext = entityContext;
        this.entities = entities;
        this.calendars = calendars;
        this.clock = clock;
        this.audit = audit;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public CurrentEntityDto current() {
        return view(entityContext.requireEntity());
    }

    /**
     * Updates holidays after the business date and the display settings.
     *
     * @throws DomainException 404 for an entity outside the caller's scope, 412 {@code stale_version}, 422
     *                         {@code holiday_in_past} for a past holiday that differs from the stored one, 400
     *                         {@code duplicate_holiday} / {@code invalid_display_settings}
     */
    @Transactional
    public CurrentEntityDto update(UUID entityId, int expectedVersion, EntitySettingsUpdate update) {
        UUID tenantId = TenantContext.require();
        LegalEntity entity = entities.find(entityId).orElseThrow(() -> DomainException.notFound("Entity", entityId));
        Integer locked = jdbc.sql("select version from legal_entity where tenant_id = :tenantId and id = :id for update")
                .param("tenantId", tenantId)
                .param("id", entityId)
                .query(Integer.class)
                .single();
        if (locked != expectedVersion) {
            throw Problems.staleVersion(locked);
        }
        LocalDate businessDate = clock.today();
        Map<String, Object> data = new LinkedHashMap<>();
        if (update.holidays() != null) {
            data.putAll(updateHolidays(tenantId, entity.calendarId(), businessDate, update.holidays()));
        }
        JsonNode settings = entity.settings();
        if (update.display() != null && !update.display().isNull()) {
            if (!update.display().isObject()) {
                throw DomainException.badRequest("invalid_display_settings", "display must be a JSON object.");
            }
            ObjectNode next = settings != null && settings.isObject() ? ((ObjectNode) settings).deepCopy()
                    : json.createObjectNode();
            next.set("display", update.display());
            settings = next;
            data.put("display", update.display());
        }
        settings = mergeR2(entityId, settings, update, data);
        if (update.mode() != null && !update.mode().isBlank() && !update.mode().strip().equals(entity.mode().name())) {
            String mode = update.mode().strip();
            if (!java.util.Set.of("FINANCE_OPS", "BOOKS").contains(mode)) {
                throw DomainException.badRequest("invalid_mode", "mode is FINANCE_OPS or BOOKS.");
            }
            jdbc.sql("update legal_entity set mode = :mode where tenant_id = :tenantId and id = :id")
                    .param("mode", mode).param("tenantId", tenantId).param("id", entityId).update();
            data.put("mode", mode);
        }
        jdbc.sql("""
                        update legal_entity set settings = cast(:settings as jsonb), version = version + 1
                        where tenant_id = :tenantId and id = :id and version = :version
                        """)
                .param("settings", json.writeValueAsString(settings == null ? json.createObjectNode() : settings))
                .param("tenantId", tenantId)
                .param("id", entityId)
                .param("version", expectedVersion)
                .update();
        audit.recordForEntity(entityId, "entity.settings_updated", "legal_entity", entityId.toString(),
                "Updated the settings of " + entity.code(), data);
        calendars.evictCache();
        return view(entities.find(entityId).orElseThrow());
    }

    /**
     * R2a/R2b entity settings (r2a 6.3, r2b 6.6): payables, expensePolicy, commerce (merged), taxRegistrationNumber,
     * close (merged), closeTemplate, exports (merged), dailyFlash (recipients must hold reports:read on the entity,
     * 422 recipient_not_eligible).
     */
    private JsonNode mergeR2(UUID entityId, JsonNode settings, EntitySettingsUpdate update, Map<String, Object> data) {
        ObjectNode next = settings != null && settings.isObject() ? ((ObjectNode) settings).deepCopy()
                : json.createObjectNode();
        boolean changed = false;
        Map<String, JsonNode> replace = new LinkedHashMap<>();
        replace.put("payables", update.payables());
        replace.put("expensePolicy", update.expensePolicy());
        replace.put("closeTemplate", update.closeTemplate());
        replace.put("dailyFlash", update.dailyFlash());
        Map<String, JsonNode> merge = new LinkedHashMap<>();
        merge.put("commerce", update.commerce());
        merge.put("close", update.close());
        merge.put("exports", update.exports());
        if (update.dailyFlash() != null && update.dailyFlash().has("recipientUserIds")) {
            for (JsonNode id : update.dailyFlash().get("recipientUserIds")) {
                UUID userId;
                try {
                    userId = UUID.fromString(id.asString());
                } catch (IllegalArgumentException e) {
                    throw recipientNotEligible(id.asString());
                }
                boolean eligible = grants.validGrants(userId, clock.today()).stream().anyMatch(
                        g -> g.covers(app.mizan.platform.security.Permission.REPORTS_READ, entityId, null));
                if (!eligible) {
                    throw recipientNotEligible(userId.toString());
                }
            }
        }
        for (Map.Entry<String, JsonNode> e : replace.entrySet()) {
            if (e.getValue() != null && !e.getValue().isNull()) {
                if (!e.getValue().isObject()) {
                    throw DomainException.badRequest("invalid_settings", e.getKey() + " must be a JSON object.");
                }
                next.set(e.getKey(), e.getValue());
                data.put(e.getKey(), e.getValue());
                changed = true;
            }
        }
        for (Map.Entry<String, JsonNode> e : merge.entrySet()) {
            if (e.getValue() != null && e.getValue().isObject()) {
                ObjectNode target = next.has(e.getKey()) && next.get(e.getKey()).isObject()
                        ? (ObjectNode) next.get(e.getKey()) : next.putObject(e.getKey());
                e.getValue().properties().forEach(p -> target.set(p.getKey(), p.getValue()));
                data.put(e.getKey(), e.getValue());
                changed = true;
            }
        }
        if (update.taxRegistrationNumber() != null) {
            next.put("taxRegistrationNumber", update.taxRegistrationNumber().strip());
            data.put("taxRegistrationNumber", update.taxRegistrationNumber().strip());
            changed = true;
        }
        if (changed) {
            audit.recordForEntity(entityId, "entity.settings_changed", "legal_entity", entityId.toString(),
                    "Changed the entity settings", data);
        }
        return changed ? next : settings;
    }

    private static DomainException recipientNotEligible(String userId) {
        return new DomainException("recipient_not_eligible", "Daily-flash recipients need reports:read on this entity.",
                org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT, Map.of("userId", userId));
    }

    private Map<String, Object> updateHolidays(UUID tenantId, UUID calendarId, LocalDate businessDate,
            List<EntitySettingsUpdate.HolidayInput> submitted) {
        Map<LocalDate, CurrentEntityDto.Holiday> stored = new TreeMap<>();
        for (CurrentEntityDto.Holiday holiday : calendar(calendarId).holidays()) {
            stored.put(holiday.date(), holiday);
        }
        Map<LocalDate, CurrentEntityDto.Holiday> next = new TreeMap<>();
        stored.values().stream().filter(h -> !h.date().isAfter(businessDate)).forEach(h -> next.put(h.date(), h));
        List<LocalDate> seen = new ArrayList<>();
        for (EntitySettingsUpdate.HolidayInput input : submitted) {
            if (seen.contains(input.date())) {
                throw new DomainException("duplicate_holiday", "The date " + input.date() + " is listed twice.",
                        HttpStatus.BAD_REQUEST, Map.of("date", input.date().toString()));
            }
            seen.add(input.date());
            CurrentEntityDto.Holiday holiday = new CurrentEntityDto.Holiday(input.date(), input.nameEn().strip(),
                    input.nameAr().strip());
            if (!input.date().isAfter(businessDate)) {
                if (!holiday.equals(stored.get(input.date()))) {
                    throw new DomainException("holiday_in_past", "Holidays on or before the business date ("
                            + businessDate + ") cannot change: business days already counted would move.",
                            HttpStatus.UNPROCESSABLE_CONTENT, Map.of("date", input.date().toString(),
                            "businessDate", businessDate.toString()));
                }
                continue;
            }
            next.put(holiday.date(), holiday);
        }
        ObjectNode names = json.createObjectNode();
        next.values().forEach(h -> {
            ObjectNode name = names.putObject(h.date().toString());
            name.put("en", h.nameEn());
            name.put("ar", h.nameAr());
        });
        jdbc.sql("""
                        update business_calendar set holiday_dates = :dates, holiday_names = cast(:names as jsonb)
                        where tenant_id = :tenantId and id = :id
                        """)
                .param("dates", next.keySet().stream().map(Date::valueOf).toArray(Date[]::new))
                .param("names", json.writeValueAsString(names))
                .param("tenantId", tenantId)
                .param("id", calendarId)
                .update();
        List<String> added = next.keySet().stream().filter(d -> !stored.containsKey(d)).map(LocalDate::toString)
                .toList();
        List<String> removed = stored.keySet().stream().filter(d -> !next.containsKey(d)).map(LocalDate::toString)
                .toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("calendarId", calendarId.toString());
        data.put("holidaysAdded", added);
        data.put("holidaysRemoved", removed);
        return data;
    }

    private CurrentEntityDto view(LegalEntity entity) {
        LocalDate businessDate = clock.today();
        List<CurrentEntityDto.ApprovalPolicySummary> matrix = jdbc.sql("""
                        select distinct on (subject_type) id, subject_type, version, effective_from, effective_to,
                               state, rules::text as rules
                        from approval_policy
                        where tenant_id = :tenantId and entity_id = :entityId and state in ('ACTIVE', 'SUPERSEDED')
                          and effective_from <= :today and (effective_to is null or effective_to >= :today)
                        order by subject_type, version desc
                        """)
                .param("tenantId", TenantContext.require())
                .param("entityId", entity.id())
                .param("today", Date.valueOf(businessDate))
                .query((rs, n) -> new CurrentEntityDto.ApprovalPolicySummary(rs.getObject("id", UUID.class),
                        rs.getString("subject_type"), rs.getInt("version"),
                        rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class),
                        rs.getString("state"), json.readTree(rs.getString("rules"))))
                .list();
        return CurrentEntityDto.of(entity, businessDate, calendar(entity.calendarId()), matrix, aiEnabled());
    }

    /** The workspace's AI flag ({@code tenant.ai_enabled}); read-only through the API (ADR-014). */
    private boolean aiEnabled() {
        return jdbc.sql("select ai_enabled from tenant where id = :tenantId")
                .param("tenantId", TenantContext.require())
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    private CurrentEntityDto.Calendar calendar(UUID calendarId) {
        return jdbc.sql("""
                        select id, code, name_en, name_ar, weekend_days, holiday_dates, holiday_names::text as names,
                               verify_note
                        from business_calendar where tenant_id = :tenantId and id = :id
                        """)
                .param("tenantId", TenantContext.require())
                .param("id", calendarId)
                .query((rs, n) -> {
                    JsonNode names = json.readTree(rs.getString("names"));
                    List<CurrentEntityDto.Holiday> holidays = new ArrayList<>();
                    for (Object date : array(rs.getArray("holiday_dates"))) {
                        LocalDate day = date instanceof Date sqlDate ? sqlDate.toLocalDate()
                                : LocalDate.parse(date.toString());
                        JsonNode name = names.path(day.toString());
                        holidays.add(new CurrentEntityDto.Holiday(day, text(name, "en"), text(name, "ar")));
                    }
                    holidays.sort(Comparator.comparing(CurrentEntityDto.Holiday::date));
                    List<Integer> weekend = Arrays.stream(array(rs.getArray("weekend_days")))
                            .filter(Objects::nonNull)
                            .map(day -> ((Number) day).intValue())
                            .sorted()
                            .toList();
                    return new CurrentEntityDto.Calendar(rs.getObject("id", UUID.class), rs.getString("code"),
                            rs.getString("name_en"), rs.getString("name_ar"), weekend, holidays,
                            rs.getString("verify_note"));
                })
                .single();
    }

    private static Object[] array(Array array) throws SQLException {
        return array == null ? new Object[0] : (Object[]) array.getArray();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }
}
