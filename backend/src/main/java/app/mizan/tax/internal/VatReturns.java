package app.mizan.tax.internal;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.party.PartyKind;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.Permission;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import app.mizan.tax.TaxJobs;
import app.mizan.tax.TaxPaymentRequest;
import app.mizan.tax.VatReturnLocked;
import app.mizan.tax.WhtReturnLocked;
import app.mizan.tax.web.VatReturnDetail;
import app.mizan.tax.web.VatReturnSummary;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VAT and WHT returns (r2b 2.2, 4.3, 6.3 T1-T4, 7.3): build from tagged postings ({@code tax.fn_return_postings}),
 * review, lock with an immutable hashed snapshot and a watermark, settlement event and TAX payment request, file with a
 * typed reference. LOCKED and FILED rows never change (MZ022, database).
 */
@Service
public class VatReturns {

    public static final String VAT = "VAT";
    public static final String WHT = "WHT";

    /** Result of a build: the return and whether it was created. */
    public record Built(UUID id, boolean created) {
    }

    private record Row(UUID id, UUID entityId, String kind, UUID authorityPartyId, UUID periodId, String periodCode,
            LocalDate periodStart, LocalDate periodEnd, String state, UUID prevReturnId, String boxMap, JsonNode boxes,
            JsonNode resolutions, UUID builtBy, Timestamp builtAt, LocalDate builtOn, UUID reviewedBy, UUID lockedBy,
            LocalDate lockedOn, Long watermark, Long prevWatermark, LocalDate prevPeriodEnd, String snapshot,
            byte[] sha, Long netMinor, String currency, String settlementEventKey, String paymentOpenItemKey,
            LocalDate dueOn, UUID filedBy, LocalDate filedOn, String filingReference, int version) {
    }

    private record BoxTotal(String box, long amount, int postings, Map<String, long[]> byTaxCode) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final BusinessEvents events;
    private final JobQueue jobs;
    private final CurrentUser user;
    private final Parties parties;
    private final LegalEntities entities;
    private final BoxMaps boxMaps;

    VatReturns(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, BusinessEvents events,
            JobQueue jobs, CurrentUser user, Parties parties, LegalEntities entities, BoxMaps boxMaps) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.events = events;
        this.jobs = jobs;
        this.user = user;
        this.parties = parties;
        this.entities = entities;
        this.boxMaps = boxMaps;
    }

    // ---------------------------------------------------------------------------------------------------- build

    @Transactional
    public Built build(UUID entityId, String kind, UUID periodId) {
        if (!VAT.equals(kind) && !WHT.equals(kind)) {
            throw DomainException.badRequest("validation_failed", "kind must be VAT or WHT.");
        }
        LegalEntity entity = entity(entityId);
        lock(entityId);
        Map<String, Object> period = period(entityId, periodId);
        LocalDate periodEnd = (LocalDate) period.get("end_date");
        LocalDate periodStart = (LocalDate) period.get("start_date");
        String periodCode = (String) period.get("code");
        if (WHT.equals(kind)) {
            if (periodEnd.getMonthValue() % 3 != 0) {
                throw new DomainException("not_quarter_end", "A WHT return is built for the last month of a quarter.",
                        HttpStatus.UNPROCESSABLE_CONTENT);
            }
            periodStart = periodEnd.withDayOfMonth(1).minusMonths(2);
            periodCode = periodEnd.getYear() + "-Q" + (periodEnd.getMonthValue() / 3);
        }
        if (!periodEnd.isBefore(clock.today())) {
            throw DomainException.conflict("period_not_ended", "The period has not ended yet.");
        }
        String boxMap = boxMapOf(entity, kind);
        if (boxMap.equals("NONE") && WHT.equals(kind)) {
            throw boxMapMissing();
        }
        Optional<Row> existing = find(entityId, kind, periodId);
        if (existing.isPresent() && Set2.LOCKED.contains(existing.get().state())) {
            throw DomainException.conflict("tax_return_locked", "This return is locked.");
        }
        UUID openEarlier = jdbc.sql("""
                        select id from tax.vat_return
                        where entity_id = :e and kind = :k and period_end < :start and state in ('DRAFT', 'REVIEWED')
                        order by period_end limit 1
                        """)
                .param("e", entityId).param("k", kind).param("start", periodStart).query(UUID.class).optional()
                .orElse(null);
        if (openEarlier != null) {
            throw new DomainException("previous_return_open", "An earlier return of this kind is not locked yet.",
                    HttpStatus.CONFLICT, Map.of("previousReturnId", openEarlier));
        }
        List<Map<String, Object>> prevRows = jdbc.sql("""
                        select id, watermark_seq, period_end from tax.vat_return
                        where entity_id = :e and kind = :k and period_end < :start and state in ('LOCKED', 'FILED')
                        order by period_end desc limit 1
                        """)
                .param("e", entityId).param("k", kind).param("start", periodStart).query().listOfRows();
        Map<String, Object> prev = prevRows.isEmpty() ? Map.of() : prevRows.getFirst();
        UUID prevId = (UUID) prev.get("id");
        Long prevWatermark = (Long) prev.get("watermark_seq");
        LocalDate prevEnd = prev.get("period_end") == null ? null : ((java.sql.Date) prev.get("period_end")).toLocalDate();
        ArrayNode boxes = boxMap.equals("NONE") ? json.createArrayNode()
                : boxesJson(compute(entityId, boxMap, periodEnd, null, prevEnd, prevWatermark), boxMap);
        Long net = boxMap.equals("NONE") ? null : netOf(boxes);
        UUID actor = user.userId();
        Timestamp now = Timestamp.from(clock.instant());
        UUID id;
        boolean created;
        if (existing.isEmpty()) {
            id = Ids.newId();
            created = true;
            UUID authority = authority(entity).id();
            jdbc.sql("""
                            insert into tax.vat_return (id, tenant_id, entity_id, kind, authority_party_id, period_id,
                                                        period_code, period_start, period_end, state, prev_return_id,
                                                        box_map, boxes, built_by, built_at, built_on, prev_watermark_seq,
                                                        prev_period_end, net_minor, currency, created_at)
                            select :id, e.tenant_id, e.id, :kind, :authority, :period, :code, :start, :end, 'DRAFT',
                                   :prev, :map, cast(:boxes as jsonb), :actor, :now, :today, :prevWm, :prevEnd, :net,
                                   :currency, :now
                            from public.legal_entity e where e.id = :e
                            """)
                    .param("id", id).param("kind", kind).param("authority", authority).param("period", periodId)
                    .param("code", periodCode).param("start", periodStart).param("end", periodEnd)
                    .param("prev", prevId).param("map", boxMap).param("boxes", json.writeValueAsString(boxes))
                    .param("actor", actor).param("now", now).param("today", clock.today())
                    .param("prevWm", prevWatermark).param("prevEnd", prevEnd).param("net", net)
                    .param("currency", entity.functionalCurrency()).param("e", entityId).update();
        } else {
            id = existing.get().id();
            created = false;
            jdbc.sql("""
                            update tax.vat_return
                            set state = 'DRAFT', boxes = cast(:boxes as jsonb), built_by = :actor, built_at = :now,
                                built_on = :today, reviewed_by = null, reviewed_at = null, prev_return_id = :prev,
                                prev_watermark_seq = :prevWm, prev_period_end = :prevEnd, net_minor = :net,
                                version = version + 1
                            where id = :id
                            """)
                    .param("boxes", json.writeValueAsString(boxes)).param("actor", actor).param("now", now)
                    .param("today", clock.today()).param("prev", prevId).param("prevWm", prevWatermark)
                    .param("prevEnd", prevEnd).param("net", net).param("id", id).update();
        }
        audit.record("tax.return_built", "vat_return", id.toString(),
                kind + " return " + periodCode + (created ? " built" : " rebuilt"),
                mapOf("kind", kind, "periodCode", periodCode, "netMinor", net));
        return new Built(id, created);
    }

    /** The period's VAT return, built as a DRAFT when absent (the first coverage resolution; r2b 4.5). */
    @Transactional
    public UUID ensureVatDraft(UUID entityId, UUID periodId) {
        return find(entityId, VAT, periodId).map(Row::id).orElseGet(() -> build(entityId, VAT, periodId).id());
    }

    // ---------------------------------------------------------------------------------------------- transition

    @Transactional
    public void transition(UUID entityId, UUID id, int version, String to, String filingReference, LocalDate filedOn) {
        lock(entityId);
        Row row = find(id, entityId).orElseThrow(() -> DomainException.notFound("VAT return", id));
        if (row.version() != version) {
            throw Problems.staleVersion(row.version());
        }
        String target = to == null ? "" : to.strip();
        boolean toDraft = "DRAFT".equals(target);
        if (!user.has(toDraft ? Permission.TAX_PREPARE : Permission.TAX_LOCK)) {
            throw DomainException.forbidden("forbidden", "You do not have permission to do this.");
        }
        if (!toDraft && "NONE".equals(row.boxMap()) && Set2.ALL.contains(target)) {
            throw boxMapMissing();
        }
        UUID actor = user.userId();
        Timestamp now = Timestamp.from(clock.instant());
        switch (target) {
            case "REVIEWED" -> {
                requireState(row, "DRAFT", target);
                for (JsonNode r : row.resolutions()) {
                    String at = r.path("resolvedAt").asString(null);
                    if (at != null && java.time.OffsetDateTime.parse(at).toInstant().isAfter(row.builtAt().toInstant())) {
                        throw DomainException.conflict("rebuild_required",
                                "A coverage resolution is newer than the last build. Rebuild the return first.");
                    }
                }
                update(id, version, "update tax.vat_return set state = 'REVIEWED', reviewed_by = :actor, "
                        + "reviewed_at = :now, version = version + 1 where id = :id and version = :v", actor, now);
                audit.record("tax.return_reviewed", "vat_return", id.toString(), row.kind() + " return "
                        + row.periodCode() + " reviewed", mapOf("periodCode", row.periodCode()));
            }
            case "DRAFT" -> {
                requireState(row, "REVIEWED", target);
                update(id, version, "update tax.vat_return set state = 'DRAFT', reviewed_by = null, reviewed_at = null,"
                        + " version = version + 1 where id = :id and version = :v", actor, now);
                audit.record("tax.return_reopened", "vat_return", id.toString(), row.kind() + " return "
                        + row.periodCode() + " back to draft", mapOf("periodCode", row.periodCode()));
            }
            case "LOCKED" -> lockReturn(row, version, actor, now);
            case "FILED" -> {
                requireState(row, "LOCKED", target);
                String ref = filingReference == null ? "" : filingReference.strip();
                LocalDate on = filedOn == null ? clock.today() : filedOn;
                if (ref.length() < 3 || ref.length() > 64 || on.isAfter(clock.today())) {
                    throw new DomainException("filing_reference_invalid",
                            "Type the authority's reference (3 to 64 characters) and a filing date up to today.",
                            HttpStatus.UNPROCESSABLE_CONTENT);
                }
                int n = jdbc.sql("""
                                update tax.vat_return set state = 'FILED', filed_by = :actor, filed_at = :now,
                                    filed_on = :on, filing_reference = :ref, version = version + 1
                                where id = :id and version = :v
                                """)
                        .param("actor", actor).param("now", now).param("on", on).param("ref", ref).param("id", id)
                        .param("v", version).update();
                if (n != 1) {
                    throw Problems.staleVersion(row.version());
                }
                audit.record("tax.return_filed", "vat_return", id.toString(), row.kind() + " return "
                        + row.periodCode() + " marked filed", mapOf("filingReference", ref, "filedOn", on.toString()));
            }
            default -> throw illegal(row.state(), target);
        }
    }

    private void lockReturn(Row row, int version, UUID actor, Timestamp now) {
        requireState(row, "REVIEWED", "LOCKED");
        LegalEntity entity = entity(row.entityId());
        LocalDate today = clock.today();
        List<Map<String, Object>> findings = List.of();
        if (VAT.equals(row.kind())) {
            findings = jdbc.sql("""
                            select finding_key, type from tax.fn_output_coverage(:e, :p, :today)
                            where resolution is null
                            """)
                    .param("e", row.entityId()).param("p", row.periodId()).param("today", today).query().listOfRows();
            if (!findings.isEmpty()) {
                throw new DomainException("coverage_unresolved", "Resolve the output-document coverage findings first.",
                        HttpStatus.CONFLICT, Map.of("findings", findings.stream().map(f -> f.get("finding_key"))
                        .toList()));
            }
        }
        long watermark = jdbc.sql("select ledger.fn_entity_seq_high_water(:e)").param("e", row.entityId())
                .query(Long.class).single();
        List<BoxTotal> totals = compute(row.entityId(), row.boxMap(), row.periodEnd(), watermark,
                row.prevPeriodEnd(), row.prevWatermark());
        ArrayNode boxes = boxesJson(totals, row.boxMap());
        long net = netOf(boxes);
        Party authority = parties.find(row.authorityPartyId()).orElseThrow();
        String openItemKey = net > 0 ? (VAT.equals(row.kind()) ? "TAX:" : "WHT:") + authority.code() + ":"
                + row.periodCode() : net < 0 ? "TAXREF:" + authority.code() + ":" + row.periodCode() : null;
        LocalDate dueOn = YearMonth.from(row.periodEnd()).plusMonths(1).atEndOfMonth();
        String eventType = VAT.equals(row.kind()) ? "VatReturnLocked" : "WhtReturnLocked";
        String eventKey = eventType + ":" + entity.code() + ":" + row.periodCode();
        ObjectNode snapshot = snapshot(row, entity, authority, boxes, net, watermark, openItemKey, today, findings);
        String canonical = CanonicalJson.write(json, snapshot);
        byte[] sha = CanonicalJson.sha256(canonical);
        int n = jdbc.sql("""
                        update tax.vat_return
                        set state = 'LOCKED', locked_by = :actor, locked_at = :now, locked_on = :today,
                            watermark_seq = :wm, snapshot = cast(:snapshot as jsonb), snapshot_sha256 = :sha,
                            boxes = cast(:boxes as jsonb), net_minor = :net, settlement_event_key = :eventKey,
                            payment_open_item_key = :item, due_on = :due, version = version + 1
                        where id = :id and version = :v
                        """)
                .param("actor", actor).param("now", now).param("today", today).param("wm", watermark)
                .param("snapshot", canonical).param("sha", sha).param("boxes", json.writeValueAsString(boxes))
                .param("net", net).param("eventKey", eventKey).param("item", openItemKey).param("due", dueOn)
                .param("id", row.id()).param("v", version).update();
        if (n != 1) {
            throw Problems.staleVersion(row.version());
        }
        String hex = CanonicalJson.hex(sha);
        Object payload;
        boolean settles = net != 0;
        if (VAT.equals(row.kind())) {
            List<VatReturnLocked.Line> lines = jdbc.sql("""
                            select account_code, box,
                                   sum(case when box in ('I2', 'I3') then -amount_minor else amount_minor end) as amount
                            from tax.fn_return_postings(:e, :map, :end, :wm, :pe, :pw)
                            where box in ('O2', 'RC2', 'I2', 'I3')
                            group by account_code, box
                            having sum(amount_minor) <> 0
                            order by box, account_code
                            """)
                    .param("e", row.entityId()).param("map", row.boxMap()).param("end", row.periodEnd())
                    .param("wm", watermark).param("pe", row.prevPeriodEnd()).param("pw", row.prevWatermark())
                    .query((rs, i) -> new VatReturnLocked.Line(rs.getString("account_code"), rs.getString("box"),
                            rs.getLong("amount")))
                    .list();
            settles = !lines.isEmpty();
            payload = new VatReturnLocked(row.id(), row.periodCode(), row.periodEnd(), authority.id(),
                    authority.code(), lines, net, openItemKey, hex);
        } else {
            Map<String, Long> w = new TreeMap<>();
            for (JsonNode b : boxes) {
                if (b.path("box").asString().startsWith("W")) {
                    w.put(b.path("box").asString(), b.path("amountMinor").asLong());
                }
            }
            payload = new WhtReturnLocked(row.id(), row.periodCode(), row.periodEnd(), authority.id(),
                    authority.code(), w, net, openItemKey);
        }
        if (settles) {
            events.submit(new BusinessEventDraft(row.entityId(), eventType, eventKey, row.periodEnd(), "tax",
                    "vat_return", row.id(), payload));
        }
        if (net > 0) {
            jobs.enqueue(TaxJobs.PAYABLES_REQUEST_TAX_PAYMENT, new TaxPaymentRequest(row.entityId(), row.id(),
                    row.kind(), authority.id(), row.periodCode(), openItemKey,
                    VAT.equals(row.kind()) ? "VAT_PAYABLE" : "WHT_DUE", net, row.currency(), dueOn));
        }
        audit.record("tax.return_locked", "vat_return", row.id().toString(), row.kind() + " return "
                        + row.periodCode() + " locked",
                mapOf("periodCode", row.periodCode(), "netMinor", net, "watermark", watermark, "sha256", hex));
    }

    private ObjectNode snapshot(Row row, LegalEntity entity, Party authority, ArrayNode boxes, long net,
            long watermark, String openItemKey, LocalDate today, List<Map<String, Object>> unresolved) {
        BoxMaps.BoxMap map = boxMaps.get(row.boxMap());
        ObjectNode s = json.createObjectNode();
        s.put("schema", "mizan.tax-return-snapshot/1");
        s.put("kind", row.kind());
        ObjectNode e = s.putObject("entity");
        e.put("code", entity.code());
        e.put("taxId", entity.settings() == null ? null : entity.settings().path("taxRegistrationNumber").asString(null));
        s.putObject("authority").put("code", authority.code());
        ObjectNode p = s.putObject("period");
        p.put("code", row.periodCode());
        p.put("start", row.periodStart().toString());
        p.put("end", row.periodEnd().toString());
        ObjectNode m = s.putObject("boxMap");
        m.put("id", map.id());
        m.put("source", map.source());
        m.put("lastVerified", map.lastVerified());
        ObjectNode w = s.putObject("watermark");
        w.put("entitySeq", watermark);
        String prevCode = row.prevReturnId() == null ? null : jdbc.sql(
                "select period_code from tax.vat_return where id = :id").param("id", row.prevReturnId())
                .query(String.class).single();
        w.put("prevPeriodCode", prevCode);
        if (row.prevWatermark() == null) {
            w.putNull("prevEntitySeq");
        } else {
            w.put("prevEntitySeq", row.prevWatermark());
        }
        w.put("prevPeriodEnd", row.prevPeriodEnd() == null ? null : row.prevPeriodEnd().toString());
        ArrayNode sb = s.putArray("boxes");
        for (JsonNode b : boxes) {
            ObjectNode c = sb.addObject();
            c.put("box", b.path("box").asString());
            c.put("amountMinor", b.path("amountMinor").asLong());
            c.put("postings", b.path("postings").asInt());
            c.set("byTaxCode", b.path("byTaxCode"));
        }
        s.put("netMinor", net);
        s.put("currency", row.currency());
        s.put("paymentOpenItemKey", openItemKey);
        if (VAT.equals(row.kind())) {
            ObjectNode cov = s.putObject("coverage");
            int resolved = row.resolutions().size();
            cov.put("findings", resolved + unresolved.size());
            cov.put("resolved", resolved);
            ArrayNode rs = cov.putArray("resolutions");
            for (JsonNode r : row.resolutions()) {
                ObjectNode x = rs.addObject();
                for (String k : List.of("findingKey", "type", "resolution", "reasonCode", "documentRef", "note")) {
                    x.set(k, r.path(k).isMissingNode() ? json.nullNode() : r.path(k));
                }
            }
            ArrayNode fi = s.putArray("feeInvoices");
            for (Map<String, Object> f : feeInvoices(row)) {
                ObjectNode x = fi.addObject();
                x.put("feeinvKey", (String) f.get("feeinv_key"));
                x.put("status", (String) f.get("status"));
                x.put("documentInternalId", (String) f.get("document_internal_id"));
            }
        }
        s.put("lockedOn", today.toString());
        return s;
    }

    // ------------------------------------------------------------------------------------------------- reading

    @Transactional(readOnly = true)
    public PageResponse<VatReturnSummary> list(UUID entityId, String kind, String state, int page, int size) {
        List<VatReturnSummary> items = jdbc.sql("""
                        select id, kind, period_code, period_start, period_end, state, net_minor, currency, due_on,
                               locked_on, filed_on, filing_reference, version
                        from tax.v_vat_return
                        where entity_id = :e and (cast(:kind as text) is null or kind = :kind)
                          and (cast(:state as text) is null or state = :state)
                        order by period_end desc, kind
                        limit :limit offset :offset
                        """)
                .param("e", entityId).param("kind", kind).param("state", state).param("limit", size + 1)
                .param("offset", page * size)
                .query((rs, i) -> new VatReturnSummary(rs.getObject("id", UUID.class), rs.getString("kind"),
                        rs.getString("period_code"), date(rs, "period_start"), date(rs, "period_end"),
                        rs.getString("state"), (Long) rs.getObject("net_minor"), rs.getString("currency"),
                        date(rs, "due_on"), date(rs, "locked_on"), date(rs, "filed_on"),
                        rs.getString("filing_reference"), rs.getInt("version")))
                .list();
        long total = jdbc.sql("""
                        select count(*) from tax.v_vat_return
                        where entity_id = :e and (cast(:kind as text) is null or kind = :kind)
                          and (cast(:state as text) is null or state = :state)
                        """)
                .param("e", entityId).param("kind", kind).param("state", state).query(Long.class).single();
        return PageResponse.of(items.size() > size ? items.subList(0, size) : items, page, size, total);
    }

    @Transactional(readOnly = true)
    public VatReturnDetail detail(UUID entityId, UUID id, String box, String taxCode, String cursor, Integer limit) {
        if ((taxCode != null || cursor != null) && box == null) {
            throw new DomainException("box_required", "Name the box to list its lines.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        Row row = find(id, entityId).orElseThrow(() -> DomainException.notFound("VAT return", id));
        BoxMaps.BoxMap map = "NONE".equals(row.boxMap()) ? null : boxMaps.get(row.boxMap());
        ObjectNode boxMap = json.createObjectNode();
        boxMap.put("id", row.boxMap());
        boxMap.put("source", map == null ? null : map.source());
        boxMap.put("lastVerified", map == null ? null : map.lastVerified());
        ArrayNode boxes = json.createArrayNode();
        for (JsonNode b : row.boxes()) {
            ObjectNode c = ((ObjectNode) b).deepCopy();
            BoxMaps.Box label = map == null ? null : map.boxes().get(b.path("box").asString());
            c.put("labelEn", label == null ? b.path("box").asString() : label.labelEn());
            c.put("labelAr", label == null ? b.path("box").asString() : label.labelAr());
            boxes.add(c);
        }
        ObjectNode watermark = json.createObjectNode();
        if (row.watermark() == null) {
            watermark.putNull("entitySeq");
        } else {
            watermark.put("entitySeq", row.watermark());
        }
        if (row.prevWatermark() == null) {
            watermark.putNull("prevEntitySeq");
        } else {
            watermark.put("prevEntitySeq", row.prevWatermark());
        }
        watermark.put("prevPeriodEnd", row.prevPeriodEnd() == null ? null : row.prevPeriodEnd().toString());
        ObjectNode coverage = json.createObjectNode();
        ArrayNode feeInvoices = json.createArrayNode();
        if (VAT.equals(row.kind())) {
            List<Map<String, Object>> findings = jdbc.sql("""
                            select finding_key, resolution from tax.fn_output_coverage(:e, :p, :today)
                            """)
                    .param("e", entityId).param("p", row.periodId()).param("today", clock.today()).query()
                    .listOfRows();
            coverage.put("findings", findings.size());
            coverage.put("unresolved", findings.stream().filter(f -> f.get("resolution") == null).count());
            if (!"NONE".equals(row.boxMap())) {
                for (Map<String, Object> f : feeInvoices(row)) {
                    ObjectNode x = feeInvoices.addObject();
                    x.put("feeinvKey", (String) f.get("feeinv_key"));
                    x.put("providerCode", (String) f.get("provider_code"));
                    x.put("status", (String) f.get("status"));
                }
            }
        }
        Boolean verified = null;
        Boolean tiesOut = null;
        if (row.snapshot() != null) {
            JsonNode snapshot = json.readTree(row.snapshot());
            verified = Arrays.equals(CanonicalJson.sha256(CanonicalJson.write(json, snapshot)), row.sha());
            ArrayNode recomputed = boxesJson(compute(entityId, row.boxMap(), row.periodEnd(), row.watermark(),
                    row.prevPeriodEnd(), row.prevWatermark()), row.boxMap());
            tiesOut = amounts(recomputed).equals(amounts(snapshot.path("boxes")));
        }
        UUID journalId = row.settlementEventKey() == null ? null : jdbc.sql("""
                        select journal_id from ledger.v_business_event where entity_id = :e and event_key = :k
                        """)
                .param("e", entityId).param("k", row.settlementEventKey()).query(UUID.class).optional().orElse(null);
        JsonNode taxPayment = null;
        if (row.paymentOpenItemKey() != null) {
            List<Map<String, Object>> pay = jdbc.sql("""
                            select a.payment_id, a.payment_state from payables.v_payment_allocation a
                            where a.open_item_key = :k order by a.payment_id limit 1
                            """)
                    .param("k", row.paymentOpenItemKey()).query().listOfRows();
            if (!pay.isEmpty()) {
                ObjectNode t = json.createObjectNode();
                t.put("paymentId", String.valueOf(pay.getFirst().get("payment_id")));
                t.put("state", (String) pay.getFirst().get("payment_state"));
                taxPayment = t;
            }
        }
        List<JsonNode> lines = null;
        String next = null;
        if (box != null) {
            int max = limit == null ? 50 : Math.max(1, Math.min(limit, 200));
            int offset = cursor == null || cursor.isBlank() ? 0 : Integer.parseInt(cursor);
            List<JsonNode> page = jdbc.sql("""
                            select posting_id, journal_id, journal_number, document_date, period_code, account_code,
                                   tax_code, tax_role, tax_key, amount_minor, source_module, source_type, source_id,
                                   (select coalesce(e.payload ->> 'vendorInvoiceNumber', e.payload ->> 'orderNumber',
                                                    e.payload ->> 'statementRef', e.event_type)
                                    from ledger.v_journal j join ledger.v_business_event e on e.id = j.business_event_id
                                    where j.id = r.journal_id) as source_label
                            from tax.fn_return_postings(:e, :map, :end, :wm, :pe, :pw) r
                            where box = :box and (cast(:code as text) is null or tax_code = :code)
                            order by entity_seq, posting_id
                            limit :limit offset :offset
                            """)
                    .param("e", entityId).param("map", row.boxMap()).param("end", row.periodEnd())
                    .param("wm", row.watermark()).param("pe", row.prevPeriodEnd()).param("pw", row.prevWatermark())
                    .param("box", box).param("code", taxCode).param("limit", max + 1).param("offset", offset)
                    .query((rs, i) -> line(rs)).list();
            if (page.size() > max) {
                next = Integer.toString(offset + max);
                page = page.subList(0, max);
            }
            lines = page;
        }
        return new VatReturnDetail(row.id(), row.kind(), row.periodCode(), row.periodStart(), row.periodEnd(),
                row.state(), row.netMinor(), row.currency(), row.dueOn(), row.lockedOn(), row.filedOn(),
                row.filingReference(), boxMap, boxes, watermark, coverage, feeInvoices, lines, next, row.version(),
                row.periodId(), row.authorityPartyId(), CanonicalJson.hex(row.sha()), verified, tiesOut, journalId,
                row.paymentOpenItemKey(), taxPayment, row.builtBy(), row.reviewedBy(), row.lockedBy(), row.filedBy(),
                row.builtOn());
    }

    // ------------------------------------------------------------------------------------------------- helpers

    private JsonNode line(ResultSet rs) throws SQLException {
        ObjectNode l = json.createObjectNode();
        l.put("postingId", rs.getString("posting_id"));
        l.put("journalId", rs.getString("journal_id"));
        l.put("journalNumber", rs.getString("journal_number"));
        l.put("documentDate", rs.getString("document_date"));
        l.put("periodCode", rs.getString("period_code"));
        l.put("accountCode", rs.getString("account_code"));
        l.put("taxCode", rs.getString("tax_code"));
        l.put("taxRole", rs.getString("tax_role"));
        l.put("taxKey", rs.getString("tax_key"));
        l.put("amountMinor", rs.getLong("amount_minor"));
        ObjectNode source = l.putObject("source");
        source.put("module", rs.getString("source_module"));
        source.put("type", rs.getString("source_type"));
        source.put("id", rs.getString("source_id"));
        String label = rs.getString("source_label");
        source.put("label", label != null ? label : rs.getString("source_module") + " " + rs.getString("source_type"));
        return l;
    }

    private List<Map<String, Object>> feeInvoices(Row row) {
        if (!VAT.equals(row.kind()) || "NONE".equals(row.boxMap())) {
            return List.of();
        }
        return jdbc.sql("""
                        select feeinv_key, provider_code, status, document_internal_id
                        from tax.fn_fee_invoice_tieout(:e, :m)
                        """)
                .param("e", row.entityId()).param("m", row.periodCode()).query().listOfRows();
    }

    private List<BoxTotal> compute(UUID entityId, String boxMap, LocalDate periodEnd, Long watermark,
            LocalDate prevEnd, Long prevWatermark) {
        Map<String, BoxTotal> byBox = new LinkedHashMap<>();
        jdbc.sql("""
                        select box, tax_code, sum(amount_minor) as amount, count(*) as n
                        from tax.fn_return_postings(:e, :map, :end, :wm, :pe, :pw)
                        group by box, tax_code
                        order by box, tax_code
                        """)
                .param("e", entityId).param("map", boxMap).param("end", periodEnd).param("wm", watermark)
                .param("pe", prevEnd).param("pw", prevWatermark)
                .query(rs -> {
                    String box = rs.getString("box");
                    BoxTotal t = byBox.computeIfAbsent(box, b -> new BoxTotal(b, 0, 0, new TreeMap<>()));
                    long amount = rs.getLong("amount");
                    int n = rs.getInt("n");
                    byBox.put(box, new BoxTotal(box, t.amount() + amount, t.postings() + n, t.byTaxCode()));
                    t.byTaxCode().put(rs.getString("tax_code"), new long[] {amount, n});
                });
        List<BoxTotal> out = new ArrayList<>(byBox.values());
        if ("EG-VAT-v1".equals(boxMap)) {
            long pending = jdbc.sql("""
                            select coalesce(sum(balance_minor), 0) from ledger.fn_account_balances(:e, :end)
                            where account_system_key = 'INPUT_VAT_PENDING'
                            """)
                    .param("e", entityId).param("end", periodEnd).query(Long.class).single();
            out.add(new BoxTotal("M1", pending, 0, new TreeMap<>()));
        }
        return out;
    }

    private ArrayNode boxesJson(List<BoxTotal> totals, String boxMap) {
        BoxMaps.BoxMap map = boxMaps.get(boxMap);
        Map<String, BoxTotal> byBox = new LinkedHashMap<>();
        totals.forEach(t -> byBox.put(t.box(), t));
        ArrayNode out = json.createArrayNode();
        long net = 0;
        for (BoxMaps.Box box : map.boxes().values()) {
            if ("N1".equals(box.box())) {
                continue;
            }
            BoxTotal t = byBox.getOrDefault(box.box(), new BoxTotal(box.box(), 0, 0, new TreeMap<>()));
            ObjectNode b = out.addObject();
            b.put("box", box.box());
            b.put("amountMinor", t.amount());
            b.put("postings", t.postings());
            ArrayNode codes = b.putArray("byTaxCode");
            t.byTaxCode().forEach((code, v) -> {
                ObjectNode c = codes.addObject();
                c.put("taxCode", code);
                c.put("amountMinor", v[0]);
                c.put("postings", (int) v[1]);
            });
            if (box.tax()) {
                net += switch (box.box()) {
                    case "I2", "I3" -> -t.amount();
                    default -> t.amount();
                };
            }
        }
        ObjectNode n1 = json.createObjectNode();
        n1.put("box", "N1");
        n1.put("amountMinor", net);
        n1.put("postings", 0);
        n1.putArray("byTaxCode");
        // N1 sits where the map lists it (before M1 for VAT, last for WHT)
        ArrayNode ordered = json.createArrayNode();
        for (BoxMaps.Box box : map.boxes().values()) {
            if ("N1".equals(box.box())) {
                ordered.add(n1);
            } else {
                for (JsonNode b : out) {
                    if (b.path("box").asString().equals(box.box())) {
                        ordered.add(b);
                    }
                }
            }
        }
        return ordered;
    }

    private static long netOf(JsonNode boxes) {
        for (JsonNode b : boxes) {
            if ("N1".equals(b.path("box").asString())) {
                return b.path("amountMinor").asLong();
            }
        }
        return 0;
    }

    private static Map<String, Long> amounts(JsonNode boxes) {
        Map<String, Long> out = new TreeMap<>();
        boxes.forEach(b -> out.put(b.path("box").asString(), b.path("amountMinor").asLong()));
        return out;
    }

    private Optional<Row> find(UUID entityId, String kind, UUID periodId) {
        return jdbc.sql("select id from tax.vat_return where entity_id = :e and kind = :k and period_id = :p")
                .param("e", entityId).param("k", kind).param("p", periodId).query(UUID.class).optional()
                .flatMap(id -> find(id, entityId));
    }

    private Optional<Row> find(UUID id, UUID entityId) {
        return jdbc.sql("""
                        select r.*, r.snapshot::text as snapshot_text, r.boxes::text as boxes_text,
                               r.coverage_resolutions::text as resolutions_text
                        from tax.vat_return r where r.id = :id and r.entity_id = :e
                        """)
                .param("id", id).param("e", entityId)
                .query((rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                        rs.getString("kind"), rs.getObject("authority_party_id", UUID.class),
                        rs.getObject("period_id", UUID.class), rs.getString("period_code"), date(rs, "period_start"),
                        date(rs, "period_end"), rs.getString("state"), rs.getObject("prev_return_id", UUID.class),
                        rs.getString("box_map"), json.readTree(rs.getString("boxes_text")),
                        json.readTree(rs.getString("resolutions_text")), rs.getObject("built_by", UUID.class),
                        rs.getTimestamp("built_at"), date(rs, "built_on"), rs.getObject("reviewed_by", UUID.class),
                        rs.getObject("locked_by", UUID.class), date(rs, "locked_on"),
                        (Long) rs.getObject("watermark_seq"), (Long) rs.getObject("prev_watermark_seq"),
                        date(rs, "prev_period_end"), rs.getString("snapshot_text"), rs.getBytes("snapshot_sha256"),
                        (Long) rs.getObject("net_minor"), rs.getString("currency"),
                        rs.getString("settlement_event_key"), rs.getString("payment_open_item_key"),
                        date(rs, "due_on"), rs.getObject("filed_by", UUID.class), date(rs, "filed_on"),
                        rs.getString("filing_reference"), rs.getInt("version")))
                .optional();
    }

    private Map<String, Object> period(UUID entityId, UUID periodId) {
        List<Map<String, Object>> rows = jdbc.sql("""
                        select id, code, kind, start_date, end_date from ledger.v_fiscal_period
                        where id = :p and entity_id = :e
                        """)
                .param("p", periodId).param("e", entityId).query().listOfRows();
        if (rows.isEmpty() || !"REGULAR".equals(rows.getFirst().get("kind"))) {
            throw DomainException.notFound("Period", periodId);
        }
        Map<String, Object> p = new LinkedHashMap<>(rows.getFirst());
        p.put("start_date", ((java.sql.Date) p.get("start_date")).toLocalDate());
        p.put("end_date", ((java.sql.Date) p.get("end_date")).toLocalDate());
        return p;
    }

    private LegalEntity entity(UUID entityId) {
        return entities.find(entityId).orElseThrow(() -> DomainException.notFound("Entity", entityId));
    }

    private static String boxMapOf(LegalEntity entity, String kind) {
        if (!"EG".equals(entity.countryPack())) {
            return "NONE";
        }
        return VAT.equals(kind) ? "EG-VAT-v1" : "EG-WHT-v1";
    }

    private Party authority(LegalEntity entity) {
        String preferred = "EG".equals(entity.countryPack()) ? "ETA" : "ZATCA";
        List<Party> all = parties.list(PartyKind.TAX_AUTHORITY);
        return all.stream().filter(p -> preferred.equals(p.code())).findFirst()
                .or(() -> all.stream().findFirst())
                .orElseThrow(() -> DomainException.conflict("authority_missing",
                        "No tax authority party exists for this entity."));
    }

    private void lock(UUID entityId) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('tax-return:' || :e, 0))")
                .param("e", entityId.toString()).query().singleRow();
    }

    private void update(UUID id, int version, String sql, UUID actor, Timestamp now) {
        var spec = jdbc.sql(sql).param("id", id).param("v", version);
        if (sql.contains(":actor")) {
            spec = spec.param("actor", actor);
        }
        if (sql.contains(":now")) {
            spec = spec.param("now", now);
        }
        if (spec.update() != 1) {
            throw Problems.staleVersion(version + 1);
        }
    }

    private static void requireState(Row row, String expected, String target) {
        if (!expected.equals(row.state())) {
            throw illegal(row.state(), target);
        }
    }

    private static DomainException illegal(String from, String to) {
        return new DomainException("illegal_transition", "A return in state " + from + " cannot move to " + to + ".",
                HttpStatus.CONFLICT, Map.of("from", from, "to", String.valueOf(to)));
    }

    private static DomainException boxMapMissing() {
        return DomainException.conflict("box_map_missing",
                "This country pack has no return box map in R2: the return only holds coverage resolutions.");
    }

    private static LocalDate date(ResultSet rs, String column) throws SQLException {
        java.sql.Date d = rs.getDate(column);
        return d == null ? null : d.toLocalDate();
    }

    static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put((String) kv[i], kv[i + 1]);
            }
        }
        return m;
    }

    private static final class Set2 {
        static final List<String> LOCKED = List.of("LOCKED", "FILED");
        static final List<String> ALL = List.of("REVIEWED", "LOCKED", "FILED");
    }
}
