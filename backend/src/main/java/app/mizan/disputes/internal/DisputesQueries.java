package app.mizan.disputes.internal;

import app.mizan.disputes.ClaimLineDecision;
import app.mizan.disputes.ClaimState;
import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RecoveryComponent;
import app.mizan.disputes.internal.Rows.ClaimRow;
import app.mizan.disputes.internal.Rows.RecoveryRow;
import app.mizan.disputes.web.ClaimDto;
import app.mizan.disputes.web.ClaimLineDto;
import app.mizan.disputes.web.ClaimSummaryDto;
import app.mizan.disputes.web.EvidenceDigits;
import app.mizan.disputes.web.ExceptionDto;
import app.mizan.disputes.web.RecoveryAllocationDto;
import app.mizan.disputes.web.RecoveryDto;
import app.mizan.platform.party.Party;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/** The read side of the disputes endpoints (docs/spec/disputes.md 10.1, 10.5, 10.6). */
@Service
@Transactional(readOnly = true)
public class DisputesQueries {

    /** Filters of {@code GET /api/exceptions}. */
    public record ExceptionFilter(List<ExceptionState> states, List<ExceptionType> types, UUID providerPartyId,
            String awb, UUID statementId, Integer expiringWithinBusinessDays) {
    }

    private static final String EXCEPTION_SELECT = "select " + DisputesStore.EXCEPTION_COLUMNS + """
            , (case when e.deadline_date >= :today
                    then platform_business_days_between(e.calendar_id, :today, e.deadline_date)
                    else -platform_business_days_between(e.calendar_id, e.deadline_date, :today) end) as bd_left,
              hl.claim_id as held_claim_id, hc.number as held_claim_number
            from disputes.exception_item e
            left join disputes.claim_line hl on hl.exception_id = e.id and hl.released is null
            left join disputes.claim hc on hc.id = hl.claim_id
            """;

    private final DisputesStore store;
    private final Support support;

    DisputesQueries(DisputesStore store, Support support) {
        this.store = store;
        this.support = support;
    }

    // --- exceptions -----------------------------------------------------------------------------------------------------

    public CursorPage<ExceptionDto> exceptions(UUID entityId, ExceptionFilter filter, String cursor, int limit) {
        StringBuilder sql = new StringBuilder(EXCEPTION_SELECT).append(" where e.entity_id = :entityId");
        Map<String, Object> params = new HashMap<>();
        params.put("entityId", entityId);
        params.put("today", support.today());
        if (filter.states() != null && !filter.states().isEmpty()) {
            sql.append(" and e.state = any(:states)");
            params.put("states", filter.states().stream().map(Enum::name).toArray(String[]::new));
        }
        if (filter.types() != null && !filter.types().isEmpty()) {
            sql.append(" and e.type = any(:types)");
            params.put("types", filter.types().stream().map(Enum::name).toArray(String[]::new));
        }
        if (filter.providerPartyId() != null) {
            sql.append(" and e.provider_party_id = :provider");
            params.put("provider", filter.providerPartyId());
        }
        if (filter.statementId() != null) {
            sql.append(" and e.statement_id = :statementId");
            params.put("statementId", filter.statementId());
        }
        if (filter.awb() != null && !filter.awb().isBlank()) {
            sql.append(" and upper(replace(e.awb, ' ', '')) like :awb");
            params.put("awb", filter.awb().replaceAll("\\s", "").toUpperCase().replace("%", "").replace("_", "")
                    + "%");
        }
        if (filter.expiringWithinBusinessDays() != null) {
            sql.append("""
                     and e.exposure_minor > 0
                     and (e.state = 'OPEN' or (e.state = 'IN_CLAIM' and hc.state = 'DRAFT'))
                     and e.deadline_date >= :today
                     and e.deadline_date <= platform_add_business_days(e.calendar_id, :today, :within)
                    """);
            params.put("within", filter.expiringWithinBusinessDays());
        }
        if (cursor != null && !cursor.isBlank()) {
            String[] parts = decodeCursor(cursor);
            sql.append(" and (e.deadline_date, e.id) > (:cursorDate, :cursorId)");
            params.put("cursorDate", LocalDate.parse(parts[0]));
            params.put("cursorId", UUID.fromString(parts[1]));
        }
        sql.append(" order by e.deadline_date, e.id limit :limit");
        params.put("limit", limit + 1);
        List<ExceptionDto> rows = store.jdbc().sql(sql.toString()).params(params).query(this::exceptionDto).list();
        if (rows.size() <= limit) {
            return CursorPage.last(rows);
        }
        List<ExceptionDto> page = rows.subList(0, limit);
        ExceptionDto last = page.getLast();
        return CursorPage.of(List.copyOf(page), encodeCursor(last.deadlineDate() + "|" + last.id()));
    }

    public ExceptionDto exception(UUID id, UUID entityId) {
        return store.jdbc().sql(EXCEPTION_SELECT + " where e.id = :id and e.entity_id = :entityId")
                .param("id", id).param("entityId", entityId).param("today", support.today())
                .query(this::exceptionDto).optional()
                .orElseThrow(() -> DomainException.notFound("Exception", id));
    }

    private ExceptionDto exceptionDto(ResultSet rs, int n) throws SQLException {
        var e = store.exceptionRow(rs, n);
        Long cap = Liability.capOf(e.liabilityRule());
        JsonNode evidence = e.evidence();
        String summaryEn = EvidenceService.text(evidence, "summaryEn");
        String summaryAr = EvidenceService.text(evidence, "summaryAr");
        return new ExceptionDto(e.id(), e.type(), e.state(), e.providerPartyId(), providerCode(e.providerPartyId()),
                e.shipmentId(), e.awb(), e.statementId(), e.statementLineIds(), e.evidenceKey(), e.component(),
                e.feeType(), e.currency(), e.exposureMinor(), e.claimableMinor(), e.recoveredMinor(),
                e.writtenOffMinor(), e.residualMinor(), Liability.nameOf(e.liabilityRule()), cap,
                e.claimableMinor() < e.exposureMinor(), e.triggerDate(), e.deadlineDate(), rs.getInt("bd_left"),
                rs.getObject("held_claim_id", UUID.class), rs.getString("held_claim_number"), e.raisedOn(),
                e.dismissalReason(), e.dismissedOn(), e.expiredOn(), e.writeOffRequestedMinor(),
                e.writeOffApprovalId(),
                summaryEn != null ? summaryEn : EvidencePack.defaultSummaryEn(e.type(), e.awb()),
                summaryAr != null ? summaryAr : EvidencePack.defaultSummaryAr(e.type(), e.awb()), e.version());
    }

    // --- claims ---------------------------------------------------------------------------------------------------------

    public PageResponse<ClaimSummaryDto> claims(UUID entityId, List<ClaimState> states, UUID providerPartyId,
            int page, int size) {
        StringBuilder where = new StringBuilder(" where c.entity_id = :entityId");
        Map<String, Object> params = new HashMap<>();
        params.put("entityId", entityId);
        if (states != null && !states.isEmpty()) {
            where.append(" and c.state = any(:states)");
            params.put("states", states.stream().map(Enum::name).toArray(String[]::new));
        }
        if (providerPartyId != null) {
            where.append(" and c.provider_party_id = :provider");
            params.put("provider", providerPartyId);
        }
        long total = store.jdbc().sql("select count(*) from disputes.claim c" + where).params(params)
                .query(Long.class).single();
        params.put("limit", size);
        params.put("offset", PageResponse.offset(page, size));
        List<ClaimSummaryDto> items = store.jdbc().sql("""
                        select c.id, c.number, c.provider_party_id, c.state, c.currency, c.period_start, c.period_end,
                               c.created_on, c.submitted_on, c.acknowledged_on, c.response_due_on, c.version,
                               t.line_count, t.claimable_minor, t.accepted_minor, t.recovered_minor
                        from disputes.claim c
                        cross join lateral (
                            select count(*) as line_count,
                                   coalesce(sum(l.claimed_minor), 0) as claimable_minor,
                                   coalesce(sum(l.accepted_minor), 0) as accepted_minor,
                                   coalesce(sum(e.recovered_minor), 0) as recovered_minor
                            from disputes.claim_line l
                            join disputes.exception_item e on e.id = l.exception_id
                            where l.claim_id = c.id and (l.released is null or c.state = 'WITHDRAWN')) t
                        """ + where + " order by c.created_on desc, c.number desc limit :limit offset :offset")
                .params(params)
                .query((rs, n) -> {
                    UUID provider = rs.getObject("provider_party_id", UUID.class);
                    return new ClaimSummaryDto(rs.getObject("id", UUID.class), rs.getString("number"), provider,
                            providerCode(provider), ClaimState.valueOf(rs.getString("state")),
                            rs.getString("currency"), rs.getObject("period_start", LocalDate.class),
                            rs.getObject("period_end", LocalDate.class), rs.getInt("line_count"),
                            rs.getLong("claimable_minor"), rs.getLong("accepted_minor"),
                            rs.getLong("recovered_minor"), rs.getObject("created_on", LocalDate.class),
                            rs.getObject("submitted_on", LocalDate.class),
                            rs.getObject("acknowledged_on", LocalDate.class),
                            rs.getObject("response_due_on", LocalDate.class), rs.getInt("version"));
                })
                .list();
        return PageResponse.of(items, page, size, total);
    }

    public ClaimDto claim(UUID id, UUID entityId) {
        ClaimRow c = store.requireClaim(id, entityId, false);
        Party provider = support.provider(c.providerPartyId());
        List<ClaimLineDto> lines = store.jdbc().sql("select " + DisputesStore.LINE_COLUMNS + """
                        , e.type, e.state as exception_state, e.awb, e.evidence_key, e.component, e.fee_type,
                          e.trigger_date, e.deadline_date, e.exposure_minor, e.claimable_minor, e.recovered_minor,
                          e.liability_rule::text as liability_rule
                        from disputes.claim_line l
                        join disputes.exception_item e on e.id = l.exception_id
                        where l.claim_id = :id
                        order by l.line_no
                        """)
                .param("id", id)
                .query((rs, n) -> {
                    var line = store.lineRow(rs, n);
                    JsonNode rule = store.tree(rs.getString("liability_rule"));
                    long exposure = rs.getLong("exposure_minor");
                    long claimable = rs.getLong("claimable_minor");
                    return new ClaimLineDto(line.lineNo(), line.exceptionId(), ExceptionType.valueOf(rs.getString("type")),
                            ExceptionState.valueOf(rs.getString("exception_state")), rs.getString("awb"),
                            rs.getString("evidence_key"), RecoveryComponent.valueOf(rs.getString("component")),
                            rs.getString("fee_type"), rs.getObject("trigger_date", LocalDate.class),
                            rs.getObject("deadline_date", LocalDate.class), exposure, line.claimedMinor(),
                            claimable < exposure, Liability.capOf(rule), line.decision(), line.acceptedMinor(),
                            rs.getLong("recovered_minor"), line.reasonCode(), line.decidedOn(),
                            line.rejectionAcceptedOn(), line.rejectionAcceptedBy(), line.released(), claimable);
                })
                .list();
        boolean counted = c.state() == ClaimState.WITHDRAWN;
        long claimable = 0;
        long accepted = 0;
        long recovered = 0;
        for (ClaimLineDto line : lines) {
            if (line.released() == null || counted) {
                claimable += line.claimedMinor();
                accepted += line.decision() == ClaimLineDecision.REJECTED ? 0 : line.acceptedMinor();
                recovered += line.recoveredMinor();
            }
        }
        return new ClaimDto(c.id(), c.number(), c.providerPartyId(), provider.code(), provider.nameEn(),
                provider.nameAr(), c.state(), c.currency(), c.periodStart(), c.periodEnd(), claimable, accepted,
                recovered, c.createdOn(), c.submittedOn(), c.acknowledgedOn(), c.respondedOn(), c.escalatedOn(),
                c.settledOn(), c.closedOn(), c.withdrawnOn(), c.responseDueOn(), c.providerReference(),
                EvidenceDigits.valueOf(c.digits()), c.recipientEmail(), c.evidencePackDocumentId(),
                c.evidenceCsvDocumentId(), c.emailDocumentId(), c.note(), c.withdrawalReason(), lines,
                recoveries(c), c.version());
    }

    public RecoveryDto recovery(UUID claimId, UUID recoveryId, UUID entityId) {
        ClaimRow c = store.requireClaim(claimId, entityId, false);
        return recoveries(c).stream().filter(r -> r.id().equals(recoveryId)).findFirst()
                .orElseThrow(() -> DomainException.notFound("Recovery", recoveryId));
    }

    private List<RecoveryDto> recoveries(ClaimRow c) {
        Map<UUID, String> awbs = new HashMap<>();
        store.jdbc().sql("""
                        select e.id, e.awb from disputes.claim_line l join disputes.exception_item e
                        on e.id = l.exception_id where l.claim_id = :id
                        """)
                .param("id", c.id()).query((rs, n) -> awbs.put(rs.getObject("id", UUID.class), rs.getString("awb")))
                .list();
        Map<UUID, List<RecoveryAllocationDto>> allocations = new HashMap<>();
        for (Rows.AllocationRow a : store.allocations(c.id())) {
            allocations.computeIfAbsent(a.recoveryId(), k -> new ArrayList<>()).add(new RecoveryAllocationDto(
                    a.exceptionId(), awbs.get(a.exceptionId()), a.amountMinor(), a.vatMinor(), a.allocatedOn()));
        }
        List<RecoveryDto> out = new ArrayList<>();
        for (RecoveryRow r : store.recoveries(c.id())) {
            List<RecoveryAllocationDto> proposed = new ArrayList<>();
            if (r.proposedAllocations() != null && r.proposedAllocations().isArray()) {
                for (JsonNode item : r.proposedAllocations()) {
                    UUID exceptionId = UUID.fromString(item.path("exceptionId").asString());
                    proposed.add(new RecoveryAllocationDto(exceptionId, awbs.get(exceptionId),
                            item.path("amountMinor").asLong(), item.path("vatMinor").asLong(), null));
                }
            }
            out.add(toDto(r, allocations.getOrDefault(r.id(), List.of()), proposed));
        }
        return out;
    }

    static RecoveryDto toDto(RecoveryRow r, List<RecoveryAllocationDto> allocations,
            List<RecoveryAllocationDto> proposed) {
        return new RecoveryDto(r.id(), r.kind(), r.state(), r.documentNumber(), r.documentDate(), r.currency(),
                r.netMinor(), r.vatMinor(), r.amountMinor(), r.allocatedMinor(), r.receivableKey(),
                r.attachmentDocumentId(), r.approvalRequestId(), r.recordedOn(), r.note(), List.copyOf(allocations),
                List.copyOf(proposed));
    }

    // --- helpers --------------------------------------------------------------------------------------------------------

    private final Map<UUID, String> providerCodes = new java.util.concurrent.ConcurrentHashMap<>();

    private String providerCode(UUID partyId) {
        // party codes are immutable; the cache is per bean and keyed by id (ids are unique across tenants)
        return providerCodes.computeIfAbsent(partyId, support::providerCode);
    }

    static String encodeCursor(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    static String[] decodeCursor(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
            if (parts.length != 2) {
                throw new IllegalArgumentException();
            }
            LocalDate.parse(parts[0]);
            UUID.fromString(parts[1]);
            return parts;
        } catch (RuntimeException e) {
            throw new DomainException("invalid_cursor", "The cursor is not valid.", HttpStatus.BAD_REQUEST, Map.of());
        }
    }
}
