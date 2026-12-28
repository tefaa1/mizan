package app.mizan.reporting.internal;

import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.money.Currencies;
import app.mizan.platform.outbox.EmailMessage;
import app.mizan.platform.outbox.Outbox;
import app.mizan.platform.security.Permission;
import app.mizan.platform.security.Role;
import app.mizan.platform.time.AppClock;
import app.mizan.reporting.SendDailyFlash;
import app.mizan.reporting.web.DailyFlash;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The daily finance flash (r2b 6.5 R2, job {@code reporting.send-daily-flash}): one query per tile, rendered for the
 * page and as a plain-text e-mail to the simulated outbox for each eligible recipient of the entity setting
 * {@code dailyFlash.recipientUserIds}.
 */
@Service
public class DailyFlashes implements JobHandler {

    public static final String JOB_TYPE = "reporting.send-daily-flash";
    static final String SUBJECT_TYPE = "daily-flash";
    static final int CLAIMS_WITHIN_BD = 5;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final ReportQueries queries;
    private final Outbox outbox;

    DailyFlashes(JdbcClient jdbc, JsonMapper json, AppClock clock, ReportQueries queries, Outbox outbox) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.queries = queries;
        this.outbox = outbox;
    }

    @Transactional(readOnly = true)
    public DailyFlash flash(UUID entityId, LocalDate date, UUID viewerUserId) {
        LegalEntity entity = queries.entity(entityId);
        LocalDate businessDate = date != null ? date : clock.today();
        LocalDate reportDate = businessDate.minusDays(1);
        ObjectNode tiles = json.createObjectNode();

        Map<String, Object> delivered = jdbc.sql("""
                        select count(*) filter (where s.delivered_on = :day)::bigint as delivered,
                               coalesce(sum(coalesce(s.final_cod_minor, s.expected_cod_minor))
                                            filter (where s.delivered_on = :day), 0)::bigint as cod,
                               count(*) filter (where s.returned_on = :day and s.delivered_on is null)::bigint as rto
                        from commerce.v_shipment s
                        where s.entity_id = :entity and (s.delivered_on = :day or s.returned_on = :day)
                          and not s.reference_only
                        """)
                .param("entity", entityId)
                .param("day", reportDate)
                .query((rs, n) -> Map.<String, Object>of("parcels", rs.getLong("delivered"), "amountMinor",
                        rs.getLong("cod"), "rto", rs.getLong("rto")))
                .single();
        tiles.set("deliveredCod", json.valueToTree(Map.of("parcels", delivered.get("parcels"), "amountMinor",
                delivered.get("amountMinor"))));
        tiles.set("rto", json.valueToTree(Map.of("parcels", delivered.get("rto"))));

        ArrayNode remittances = tiles.putArray("remittances");
        jdbc.sql("""
                        with items as (
                            select o.party_id, o.item_key, o.balance_minor, o.opened_on
                            from ledger.v_open_item o
                            where o.entity_id = :entity and o.key_prefix = 'REMIT' and o.party_id is not null),
                             received as (
                            select p.party_id, coalesce(sum(-p.functional_amount_minor), 0)::bigint as amount
                            from ledger.v_posting p
                            where p.entity_id = :entity and p.account_system_key = 'REMITTANCE_IN_TRANSIT'
                              and p.functional_amount_minor < 0 and p.document_date = :day
                              and p.party_id is not null
                            group by p.party_id)
                        select pt.code,
                               coalesce(sum(i.balance_minor) filter (where i.balance_minor <> 0), 0)::bigint as expected,
                               coalesce(max(r.amount), 0)::bigint as received,
                               count(*) filter (where i.balance_minor <> 0
                                   and platform_business_days_between(e.calendar_id, i.opened_on, :day)
                                       > coalesce((select t.expected_lag_bd from settlement.v_contract_terms t
                                                   where t.entity_id = :entity and t.provider_party_id = pt.id
                                                     and t.effective_from <= :day
                                                   order by t.effective_from desc limit 1), 3))::bigint as overdue
                        from items i
                        join party pt on pt.id = i.party_id
                        join legal_entity e on e.id = :entity
                        left join received r on r.party_id = i.party_id
                        group by pt.id, pt.code
                        having coalesce(sum(i.balance_minor) filter (where i.balance_minor <> 0), 0) <> 0
                            or coalesce(max(r.amount), 0) <> 0
                        order by pt.code
                        """)
                .param("entity", entityId)
                .param("day", reportDate)
                .query((rs, n) -> remittances.add(json.valueToTree(Map.of("providerCode", rs.getString(1),
                        "expectedMinor", rs.getLong(2), "receivedMinor", rs.getLong(3),
                        "overdueItems", rs.getLong(4)))))
                .list();

        ArrayNode money = tiles.putArray("moneyAccounts");
        jdbc.sql("""
                        select m.code, m.name, m.currency, coalesce(b.balance_minor, 0)::bigint as balance
                        from banking.v_money_account m
                        left join ledger.fn_account_balances(:entity, :day) b on b.account_id = m.ledger_account_id
                        where m.entity_id = :entity and m.state <> 'CLOSED'
                        order by m.code
                        """)
                .param("entity", entityId)
                .param("day", reportDate)
                .query((rs, n) -> money.add(json.valueToTree(Map.of("code", rs.getString(1), "name",
                        rs.getString(2), "currency", rs.getString(3), "balanceMinor", rs.getLong(4)))))
                .list();

        tiles.set("paymentsDue", jdbc.sql("""
                        select count(*)::bigint, coalesce(sum(p.amount_minor), 0)::bigint
                        from payables.v_payment p
                        where p.entity_id = :entity and p.state in ('APPROVED', 'SCHEDULED')
                          and coalesce(p.needed_by, :today) <= :today
                        """)
                .param("entity", entityId)
                .param("today", businessDate)
                .query((rs, n) -> (JsonNode) json.valueToTree(Map.of("status", "AVAILABLE", "count", rs.getLong(1),
                        "amountMinor", rs.getLong(2))))
                .single());
        tiles.set("chequesDue", jdbc.sql("""
                        select count(*)::bigint, coalesce(sum(p.amount_minor), 0)::bigint
                        from payables.v_payment p
                        where p.entity_id = :entity and p.method = 'CHEQUE' and p.state = 'SENT'
                          and p.cheque_date <= :today
                        """)
                .param("entity", entityId)
                .param("today", businessDate)
                .query((rs, n) -> (JsonNode) json.valueToTree(Map.of("status", "AVAILABLE", "count", rs.getLong(1),
                        "amountMinor", rs.getLong(2))))
                .single());
        tiles.set("approvalsWaiting", jdbc.sql("""
                        select count(*)::bigint, coalesce(sum(a.amount_minor), 0)::bigint
                        from approval_request a
                        where a.entity_id = :entity and a.state = 'PENDING'
                        """)
                .param("entity", entityId)
                .query((rs, n) -> (JsonNode) json.valueToTree(Map.of("count", rs.getLong(1), "amountMinor", rs.getLong(2))))
                .single());
        tiles.set("claimsNearWindow", jdbc.sql("""
                        select count(*)::bigint, coalesce(sum(x.exposure_minor), 0)::bigint
                        from disputes.v_exception x
                        join legal_entity e on e.id = x.entity_id
                        where x.entity_id = :entity and x.state in ('OPEN', 'IN_CLAIM')
                          and x.deadline_date >= :today
                          and x.deadline_date <= platform_add_business_days(coalesce(x.calendar_id, e.calendar_id),
                                                                            :today, :within)
                        """)
                .param("entity", entityId)
                .param("today", businessDate)
                .param("within", CLAIMS_WITHIN_BD)
                .query((rs, n) -> (JsonNode) json.valueToTree(Map.of("count", rs.getLong(1), "exposureMinor", rs.getLong(2))))
                .single());

        List<UUID> recipients = recipientIds(entity);
        return new DailyFlash(entityId, businessDate, reportDate, tiles,
                new DailyFlash.FlashRecipients(recipients.size(),
                        viewerUserId != null && recipients.contains(viewerUserId)),
                entity.functionalCurrency());
    }

    static List<UUID> recipientIds(LegalEntity entity) {
        Set<UUID> ids = new LinkedHashSet<>();
        if (entity.settings() != null) {
            JsonNode list = entity.settings().path("dailyFlash").path("recipientUserIds");
            if (list.isArray()) {
                for (JsonNode id : list) {
                    try {
                        ids.add(UUID.fromString(id.asString()));
                    } catch (IllegalArgumentException ignored) {
                        // not a user id: skipped
                    }
                }
            }
        }
        return List.copyOf(ids);
    }

    // --- the job ------------------------------------------------------------------------------------------------------

    @Override
    public String type() {
        return JOB_TYPE;
    }

    @Override
    public void handle(JsonNode payload) {
        SendDailyFlash job = json.treeToValue(payload, SendDailyFlash.class);
        send(job.entityId(), job.businessDate());
    }

    /** Sends the flash of a business date once (idempotent on the outbox documents); returns the e-mails queued. */
    @Transactional
    public int send(UUID entityId, LocalDate businessDate) {
        UUID subject = subjectId(entityId, businessDate);
        boolean sent = jdbc.sql("""
                        select exists(select 1 from document d
                                      where d.kind = 'EMAIL' and d.subject_type = :type and d.subject_id = :subject)
                        """)
                .param("type", SUBJECT_TYPE)
                .param("subject", subject)
                .query(Boolean.class)
                .single();
        if (sent) {
            return 0;
        }
        LegalEntity entity = queries.entity(entityId);
        List<UUID> ids = recipientIds(entity);
        if (ids.isEmpty()) {
            return 0;
        }
        record Grant(UUID userId, String email, String role, boolean covers) {
        }
        Map<UUID, String> eligible = new LinkedHashMap<>();
        jdbc.sql("""
                        select u.id, u.email, g.role,
                               (g.entity_ids is null or :entity = any (g.entity_ids)) as covers
                        from app_user u
                        join role_grant g on g.user_id = u.id
                        where u.id in (:ids) and u.active and g.state = 'ACTIVE'
                          and g.valid_from <= :today and (g.valid_to is null or g.valid_to >= :today)
                        """)
                .param("entity", entityId)
                .param("ids", ids)
                .param("today", businessDate)
                .query((rs, n) -> new Grant(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getBoolean(4)))
                .list()
                .forEach(g -> {
                    boolean reads = Role.fromKey(g.role()).map(r -> r.permissions().contains(Permission.REPORTS_READ))
                            .orElse(false);
                    if (reads && g.covers()) {
                        eligible.put(g.userId(), g.email());
                    }
                });
        if (eligible.isEmpty()) {
            return 0;
        }
        DailyFlash flash = flash(entityId, businessDate, null);
        String body = render(entity, flash);
        String title = "Daily flash " + entity.code() + " " + flash.reportDate();
        for (String email : eligible.values()) {
            outbox.queueEmail(new EmailMessage(entityId, List.of(email), title, body, List.of(), SUBJECT_TYPE,
                    subject));
        }
        return eligible.size();
    }

    static UUID subjectId(UUID entityId, LocalDate businessDate) {
        return UUID.nameUUIDFromBytes(("flash:" + entityId + ":" + businessDate).getBytes(StandardCharsets.UTF_8));
    }

    static String render(LegalEntity entity, DailyFlash flash) {
        String ccy = entity.functionalCurrency();
        JsonNode t = flash.tiles();
        StringBuilder text = new StringBuilder();
        text.append("Daily flash: ").append(entity.nameEn()).append(" (").append(entity.code()).append(")\n");
        text.append("Figures of ").append(flash.reportDate()).append("\n\n");
        text.append("Delivered COD: ").append(t.path("deliveredCod").path("parcels").asLong()).append(" parcels, ")
                .append(money(t.path("deliveredCod").path("amountMinor").asLong(), ccy)).append('\n');
        text.append("Returned to origin: ").append(t.path("rto").path("parcels").asLong()).append(" parcels\n");
        for (JsonNode r : t.path("remittances")) {
            text.append("Remittances ").append(r.path("providerCode").asString()).append(": expected ")
                    .append(money(r.path("expectedMinor").asLong(), ccy)).append(", received ")
                    .append(money(r.path("receivedMinor").asLong(), ccy)).append(", overdue items ")
                    .append(r.path("overdueItems").asLong()).append('\n');
        }
        for (JsonNode m : t.path("moneyAccounts")) {
            text.append("Account ").append(m.path("code").asString()).append(": ")
                    .append(money(m.path("balanceMinor").asLong(), m.path("currency").asString())).append('\n');
        }
        text.append("Payments due: ").append(t.path("paymentsDue").path("count").asLong()).append(", ")
                .append(money(t.path("paymentsDue").path("amountMinor").asLong(), ccy)).append('\n');
        text.append("Cheques due: ").append(t.path("chequesDue").path("count").asLong()).append(", ")
                .append(money(t.path("chequesDue").path("amountMinor").asLong(), ccy)).append('\n');
        text.append("Approvals waiting: ").append(t.path("approvalsWaiting").path("count").asLong()).append(", ")
                .append(money(t.path("approvalsWaiting").path("amountMinor").asLong(), ccy)).append('\n');
        text.append("Claims near their window: ").append(t.path("claimsNearWindow").path("count").asLong())
                .append(", ").append(money(t.path("claimsNearWindow").path("exposureMinor").asLong(), ccy))
                .append('\n');
        text.append("\nSimulated data. Sent by Mizan to the simulated outbox.\n");
        return text.toString();
    }

    static String money(long minor, String currency) {
        int scale = Currencies.isSupported(currency) ? Currencies.minorUnits(currency) : 2;
        return BigDecimal.valueOf(minor, scale).toPlainString() + " " + currency;
    }

}
