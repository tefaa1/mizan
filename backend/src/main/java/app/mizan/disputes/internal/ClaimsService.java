package app.mizan.disputes.internal;

import app.mizan.disputes.ClaimLineDecision;
import app.mizan.disputes.ClaimRecovered;
import app.mizan.disputes.ClaimState;
import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.RecoveryComponent;
import app.mizan.disputes.RecoveryKind;
import app.mizan.disputes.RecoveryState;
import app.mizan.disputes.internal.Rows.ClaimRow;
import app.mizan.disputes.internal.Rows.ExceptionRow;
import app.mizan.disputes.internal.Rows.LineRow;
import app.mizan.disputes.internal.Rows.RecoveryRow;
import app.mizan.disputes.web.EvidenceDigits;
import app.mizan.disputes.web.RecordRecoveryRequest;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.OpenItemKeys;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Money;
import app.mizan.platform.outbox.EmailMessage;
import app.mizan.platform.outbox.Outbox;
import app.mizan.platform.party.Party;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The claim state machine (docs/spec/disputes.md sections 7-10): creation and numbering, submission with the frozen
 * evidence and the e-mail, acknowledgement, decisions (response files, manual, lump sums), recoveries with their
 * allocations and the ClaimRecovered event, accepted rejections, and escalation.
 */
@Service
public class ClaimsService {

    static final int DEFAULT_RESPONSE_TIME_BD = 10;

    static final Set<ClaimState> SENT_OPEN = Set.of(ClaimState.SUBMITTED, ClaimState.ACKNOWLEDGED,
            ClaimState.ESCALATED, ClaimState.RESPONDED, ClaimState.NEGOTIATING);

    /** An invalid exception of a claim request (409 {@code claim_lines_invalid}). */
    public record InvalidLine(UUID exceptionId, String reason) {
    }

    /** A recorded recovery. */
    public record RecoveryResult(UUID recoveryId, boolean pendingApproval) {
    }

    /** One amount to allocate. */
    record Share(UUID exceptionId, long amountMinor) {
    }

    private final DisputesStore store;
    private final Support support;
    private final ClaimProgress progress;
    private final EvidenceService evidence;
    private final Documents documents;
    private final Outbox outbox;
    private final Approvals approvals;
    private final BusinessEvents events;
    private final LegalEntities entities;

    ClaimsService(DisputesStore store, Support support, ClaimProgress progress, EvidenceService evidence,
            Documents documents, Outbox outbox, Approvals approvals, BusinessEvents events, LegalEntities entities) {
        this.store = store;
        this.support = support;
        this.progress = progress;
        this.evidence = evidence;
        this.documents = documents;
        this.outbox = outbox;
        this.approvals = approvals;
        this.events = events;
        this.entities = entities;
    }

    // --- create (10.4, 9.4) ---------------------------------------------------------------------------------------------

    @Transactional
    public UUID create(UUID entityId, List<UUID> exceptionIds, String note) {
        List<UUID> requested = List.copyOf(new LinkedHashSet<>(exceptionIds));
        Map<UUID, ExceptionRow> locked = store.lockExceptions(requested).stream()
                .collect(Collectors.toMap(ExceptionRow::id, Function.identity()));
        LocalDate today = support.today();
        List<InvalidLine> invalid = new ArrayList<>();
        ExceptionRow first = null;
        for (UUID id : requested) {
            ExceptionRow e = locked.get(id);
            if (e == null || !e.entityId().equals(entityId)) {
                invalid.add(new InvalidLine(id, "NOT_FOUND"));
                continue;
            }
            if (first == null) {
                first = e;
            }
            if (e.state() != ExceptionState.OPEN || store.heldLineOf(id).isPresent()) {
                invalid.add(new InvalidLine(id, "NOT_OPEN"));
            } else if (!e.providerPartyId().equals(first.providerPartyId())) {
                invalid.add(new InvalidLine(id, "MIXED_PROVIDER"));
            } else if (!e.currency().equals(first.currency())) {
                invalid.add(new InvalidLine(id, "MIXED_CURRENCY"));
            } else if (e.deadlineDate().isBefore(today)) {
                invalid.add(new InvalidLine(id, "DEADLINE_PASSED"));
            } else if (e.claimableLeftMinor() <= 0) {
                invalid.add(new InvalidLine(id, "NOTHING_TO_CLAIM"));
            }
        }
        if (!invalid.isEmpty() || first == null) {
            throw linesInvalid(invalid);
        }
        List<ExceptionRow> lines = requested.stream().map(locked::get)
                .sorted(Comparator.comparing(ExceptionRow::triggerDate)
                        .thenComparing(e -> e.awb() == null ? "" : e.awb())
                        .thenComparing(ExceptionRow::id))
                .toList();
        store.jdbc().sql("select pg_advisory_xact_lock(hashtextextended('disputes.claim-number:' || cast(:entityId as text), 0))::text")
                .param("entityId", entityId).query(String.class).single();
        int year = today.getYear();
        int seq = store.jdbc().sql("""
                        select coalesce(max(number_seq), 0) + 1 from disputes.claim
                        where entity_id = :entityId and number_year = :year
                        """)
                .param("entityId", entityId).param("year", year).query(Integer.class).single();
        String number = "CLM-%d-%04d".formatted(year, seq);
        UUID claimId = Ids.newId();
        UUID user = support.userId();
        LocalDate periodStart = lines.stream().map(ExceptionRow::triggerDate).min(LocalDate::compareTo).orElseThrow();
        LocalDate periodEnd = lines.stream().map(ExceptionRow::triggerDate).max(LocalDate::compareTo).orElseThrow();
        store.jdbc().sql("""
                        insert into disputes.claim (id, tenant_id, entity_id, number, number_year, number_seq,
                            provider_party_id, state, currency, period_start, period_end, created_on, digits, note,
                            created_by, version)
                        values (:id, :tenantId, :entityId, :number, :year, :seq, :provider, 'DRAFT', :currency,
                                :periodStart, :periodEnd, :today, 'LATIN', :note, :user, 0)
                        """)
                .param("id", claimId).param("tenantId", TenantContext.require()).param("entityId", entityId)
                .param("number", number).param("year", year).param("seq", seq)
                .param("provider", first.providerPartyId()).param("currency", first.currency())
                .param("periodStart", periodStart).param("periodEnd", periodEnd).param("today", today)
                .param("note", note).param("user", user).update();
        int lineNo = 0;
        long claimed = 0;
        for (ExceptionRow e : lines) {
            lineNo++;
            store.jdbc().sql("""
                            insert into disputes.claim_line (id, tenant_id, entity_id, claim_id, exception_id, line_no,
                                                             claimed_minor)
                            values (:id, :tenantId, :entityId, :claimId, :exceptionId, :lineNo, :claimed)
                            """)
                    .param("id", Ids.newId()).param("tenantId", TenantContext.require()).param("entityId", entityId)
                    .param("claimId", claimId).param("exceptionId", e.id()).param("lineNo", lineNo)
                    .param("claimed", e.claimableLeftMinor()).update();
            claimed += e.claimableLeftMinor();
            store.bumpException(e.id(), ExceptionState.IN_CLAIM);
            support.audit(entityId, "exception.claimed", "exception", e.id(),
                    "Added " + e.label() + " to claim " + number,
                    Support.transition(ExceptionState.OPEN, ExceptionState.IN_CLAIM, "claimId", claimId,
                            "lineNo", lineNo, "claimedMinor", e.claimableLeftMinor()));
        }
        support.audit(entityId, "claim.created", "claim", claimId,
                "Created claim " + number + " with " + lines.size() + " lines, "
                        + Money.of(claimed, first.currency()).format() + " claimed",
                Support.transition(null, ClaimState.DRAFT, "number", number, "lineCount", lines.size(),
                        "claimedMinor", claimed, "providerPartyId", first.providerPartyId()));
        return claimId;
    }

    // --- submit (10.7, 9.5) ---------------------------------------------------------------------------------------------

    @Transactional
    public UUID submit(UUID claimId, UUID entityId, int version, EvidenceDigits digitsRequested) {
        ClaimRow claim = store.requireClaim(claimId, entityId, true);
        Support.checkVersion(version, claim.version());
        Transitions.require(claim.state(), ClaimState.SUBMITTED);
        List<LineRow> held = store.heldLines(claimId);
        LocalDate today = support.today();
        if (held.isEmpty()) {
            throw Support.conflict("claim_lines_invalid", "The claim has no lines to send.",
                    Map.of("invalid", List.of()));
        }
        List<InvalidLine> invalid = new ArrayList<>();
        Map<UUID, ExceptionRow> exceptions = store.lockExceptions(held.stream().map(LineRow::exceptionId).toList())
                .stream().collect(Collectors.toMap(ExceptionRow::id, Function.identity()));
        for (LineRow line : held) {
            ExceptionRow e = exceptions.get(line.exceptionId());
            if (e.state() != ExceptionState.IN_CLAIM) {
                invalid.add(new InvalidLine(e.id(), "NOT_IN_CLAIM"));
            } else if (e.deadlineDate().isBefore(today)) {
                invalid.add(new InvalidLine(e.id(), "DEADLINE_PASSED"));
            }
        }
        if (!invalid.isEmpty()) {
            throw linesInvalid(invalid);
        }
        Party provider = support.provider(claim.providerPartyId());
        String recipient = recipient(provider);
        Optional<DisputesStore.Terms> terms = store.terms(claim.entityId(), claim.providerPartyId(), today, null);
        int responseTime = terms.map(DisputesStore.Terms::responseTimeBd).filter(t -> t != null && t > 0)
                .orElse(DEFAULT_RESPONSE_TIME_BD);
        UUID calendar = terms.map(DisputesStore.Terms::calendarId).orElseGet(() -> claimCalendar(claim));
        LocalDate due = addBusinessDays(calendar, today, responseTime);
        EvidenceDigits digits = digitsRequested == null ? EvidenceDigits.LATIN : digitsRequested;

        EvidencePack.Claim packClaim = evidence.packClaim(claim, today, due);
        List<EvidencePack.Line> packLines = evidence.packLines(claim);
        byte[] pack = EvidencePack.html(packClaim, packLines, digits).getBytes(StandardCharsets.UTF_8);
        byte[] csv = EvidencePack.csv(packClaim, packLines);
        ObjectNode meta = support.json.createObjectNode();
        meta.put("claimNumber", claim.number());
        meta.put("digits", digits.name());
        DocumentRef packRef = documents.store(new NewDocument(claim.entityId(), DocumentKind.EVIDENCE_PACK, "claim",
                claimId, "disputes:evidence-pack:" + claimId, claim.number() + "-evidence.html", "text/html", meta),
                pack);
        DocumentRef csvRef = documents.store(new NewDocument(claim.entityId(), DocumentKind.EVIDENCE_CSV, "claim",
                claimId, "disputes:evidence-csv:" + claimId, claim.number() + "-evidence.csv", "text/csv", meta), csv);
        long claimed = held.stream().mapToLong(LineRow::claimedMinor).sum();
        String entityName = entities.find(claim.entityId()).map(le -> le.nameEn()).orElse("");
        DocumentRef email = outbox.queueEmail(new EmailMessage(claim.entityId(), List.of(recipient),
                "Claim " + claim.number() + " - " + entityName + " - " + held.size() + " shipments",
                emailBody(claim, provider, entityName, held.size(), claimed, due), List.of(csvRef, packRef), "claim",
                claimId));
        store.jdbc().sql("""
                        update disputes.claim
                        set state = 'SUBMITTED', submitted_on = :today, response_time_bd = :responseTime,
                            response_due_on = :due, digits = :digits, recipient_email = :recipient,
                            evidence_pack_document_id = :pack, evidence_csv_document_id = :csv,
                            email_document_id = :email, version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("today", today).param("responseTime", responseTime).param("due", due)
                .param("digits", digits.name()).param("recipient", recipient).param("pack", packRef.id())
                .param("csv", csvRef.id()).param("email", email.id()).param("now", store.now()).param("id", claimId)
                .update();
        support.audit(claim.entityId(), "claim.submitted", "claim", claimId,
                "Sent claim " + claim.number() + " to " + provider.code() + " (" + recipient + "): "
                        + Money.of(claimed, claim.currency()).format(),
                Support.transition(ClaimState.DRAFT, ClaimState.SUBMITTED, "recipient", recipient,
                        "responseDueOn", due, "digits", digits, "evidencePackDocumentId", packRef.id(),
                        "evidenceCsvDocumentId", csvRef.id(), "emailDocumentId", email.id(),
                        "claimedMinor", claimed));
        return claimId;
    }

    static String recipient(Party provider) {
        JsonNode settings = provider.settings();
        String claims = settings == null ? null : settings.path("claimsEmail").asString(null);
        if (claims != null && !claims.isBlank()) {
            return claims.strip();
        }
        if (provider.email() != null && !provider.email().isBlank()) {
            return provider.email().strip();
        }
        throw Support.conflict("provider_email_missing",
                "The provider has no e-mail address for claims. Add one in the provider's settings.",
                Map.of("providerCode", provider.code()));
    }

    private String emailBody(ClaimRow claim, Party provider, String entityName, int count, long claimed,
            LocalDate due) {
        String amount = Money.of(claimed, claim.currency()).format();
        return "Dear " + provider.nameEn() + ",\n\n"
                + "Please find attached claim " + claim.number() + " from " + entityName + " for " + count
                + " shipments, " + amount + " in total. The evidence pack and a CSV of the cited rows are attached.\n"
                + "Please confirm receipt and reply by " + due + " with your decision per AWB (ACCEPTED, REJECTED or "
                + "PARTIAL, with a reason code and the accepted amount), quoting " + claim.number() + ".\n\n"
                + "السادة " + (provider.nameAr() == null ? provider.nameEn() : provider.nameAr()) + "،\n\n"
                + "مرفق المطالبة رقم " + claim.number() + " عن " + count + " شحنة بإجمالي " + amount + ". "
                + "برجاء تأكيد الاستلام والرد قبل " + due + " بالقرار لكل بوليصة مع ذكر رقم المطالبة.\n";
    }

    // --- acknowledge (10.8) ---------------------------------------------------------------------------------------------

    @Transactional
    public UUID acknowledge(UUID claimId, UUID entityId, int version, LocalDate acknowledgedOn, String reference) {
        ClaimRow claim = store.requireClaim(claimId, entityId, true);
        Support.checkVersion(version, claim.version());
        Transitions.require(claim.state(), ClaimState.ACKNOWLEDGED);
        LocalDate today = support.today();
        if (acknowledgedOn.isBefore(claim.submittedOn()) || acknowledgedOn.isAfter(today)) {
            throw Support.unprocessable("invalid_date", "The acknowledgement date must lie between the submission date "
                    + claim.submittedOn() + " and today " + today + ".", Map.of("submittedOn",
                    claim.submittedOn().toString(), "today", today.toString()));
        }
        LocalDate due = claim.responseDueOn();
        if (claim.state() == ClaimState.ESCALATED) {
            int responseTime = claim.responseTimeBd() == null ? DEFAULT_RESPONSE_TIME_BD : claim.responseTimeBd();
            due = addBusinessDays(claimCalendar(claim), acknowledgedOn, responseTime);
        }
        String ref = reference.strip();
        store.jdbc().sql("""
                        update disputes.claim
                        set state = 'ACKNOWLEDGED', acknowledged_on = :ack, provider_reference = :reference,
                            response_due_on = :due, version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("ack", acknowledgedOn).param("reference", ref).param("due", due)
                .param("now", store.now()).param("id", claimId).update();
        support.audit(claim.entityId(), "claim.acknowledged", "claim", claimId,
                "The provider acknowledged claim " + claim.number() + " (" + ref + ")",
                Support.transition(claim.state(), ClaimState.ACKNOWLEDGED, "acknowledgedOn", acknowledgedOn,
                        "providerReference", ref, "responseDueOn", due));
        return claimId;
    }

    // --- manual decision (O-1, additive) --------------------------------------------------------------------------------

    @Transactional
    public UUID decideLine(UUID claimId, UUID entityId, int version, UUID exceptionId, long acceptedMinor,
            String reasonCode, LocalDate decidedOn) {
        ClaimRow claim = store.requireClaim(claimId, entityId, true);
        Support.checkVersion(version, claim.version());
        if (!SENT_OPEN.contains(claim.state())) {
            throw Transitions.illegal(claim.state().name(), ClaimState.RESPONDED.name(),
                    "Lines are decided only on a sent claim that is not settled.");
        }
        LineRow line = store.heldLines(claimId).stream().filter(l -> l.exceptionId().equals(exceptionId)).findFirst()
                .orElseThrow(() -> DomainException.notFound("Claim line", exceptionId));
        if (line.decided()) {
            throw Transitions.illegal(line.decision().name(), "DECIDED", "The line is already decided.");
        }
        if (acceptedMinor < 0 || acceptedMinor > line.claimedMinor()) {
            throw Support.unprocessable("amount_mismatch", "The accepted amount must lie between 0 and the claimed "
                    + "amount.", Map.of("claimedMinor", line.claimedMinor()));
        }
        LocalDate date = decidedOn == null ? support.today() : decidedOn;
        progress.decide(claim, line, acceptedMinor, reasonCode, date, "MANUAL", null, null, false);
        progress.responded(claim, date, null);
        progress.evaluate(claimId);
        store.touchClaim(claimId);
        return claimId;
    }

    // --- response files (9.6) -------------------------------------------------------------------------------------------

    /** Applies a published COURIER_RESPONSE statement. Returns the number of lines decided. */
    @Transactional
    public int applyResponse(UUID statementId) {
        record Stmt(UUID entityId, UUID counterparty) {
        }
        Optional<Stmt> statement = store.jdbc().sql("""
                        select s.entity_id, s.counterparty_party_id from intake.v_statement s where s.id = :id
                        """)
                .param("id", statementId)
                .query((rs, n) -> new Stmt(rs.getObject("entity_id", UUID.class),
                        rs.getObject("counterparty_party_id", UUID.class)))
                .optional();
        if (statement.isEmpty() || statement.get().counterparty() == null) {
            return 0;
        }
        UUID entityId = statement.get().entityId();
        UUID provider = statement.get().counterparty();
        record ResponseRow(UUID id, int lineNo, String awb, String reference, long accepted, LocalDate date,
                String reasonCode, String claimNumber, Long claimed) {
        }
        List<ResponseRow> rows = store.jdbc().sql("""
                        select l.id, l.line_no, l.awb_normalized, l.reference, l.amount_minor, l.txn_date,
                               l.payload ->> 'reasonCode' as reason_code, l.payload ->> 'claimNumber' as claim_number,
                               case when jsonb_typeof(l.payload -> 'claimedMinor') = 'number'
                                    then (l.payload ->> 'claimedMinor')::bigint end as claimed_minor
                        from intake.v_statement_line l
                        where l.statement_id = :id
                        order by l.line_no
                        """)
                .param("id", statementId)
                .query((rs, n) -> new ResponseRow(rs.getObject("id", UUID.class), rs.getInt("line_no"),
                        rs.getString("awb_normalized"), rs.getString("reference"), rs.getLong("amount_minor"),
                        rs.getObject("txn_date", LocalDate.class), rs.getString("reason_code"),
                        rs.getString("claim_number"), (Long) rs.getObject("claimed_minor")))
                .list();
        int decided = 0;
        Set<UUID> touched = new LinkedHashSet<>();
        for (ResponseRow row : rows) {
            if (row.awb() == null || alreadyDecidedFrom(row.id())) {
                continue;
            }
            List<ResponseMatcher.Candidate> candidates = candidates(entityId, provider);
            ResponseMatcher.Result result = ResponseMatcher.match(new ResponseMatcher.Row(row.awb(),
                    row.claimNumber(), row.claimed(), row.accepted()), candidates);
            if (result.match() == null) {
                support.auditRule(entityId, "claim.response_row_unmatched", "statement", statementId,
                        "Response row " + row.lineNo() + " (" + row.awb() + ") matches no open claim line",
                        Support.transition(null, null, "statementLineId", row.id(), "awb", row.awb(),
                                "reason", result.unmatchedReason()));
                continue;
            }
            ResponseMatcher.Candidate match = result.match();
            ClaimRow claim = store.requireClaim(match.claimId(), null, true);
            LineRow line = store.heldLines(claim.id()).stream()
                    .filter(l -> l.exceptionId().equals(match.exceptionId())).findFirst().orElseThrow();
            LocalDate date = row.date() == null ? support.today() : row.date();
            progress.decide(claim, line, row.accepted(), row.reasonCode(), date, "RESPONSE_FILE", statementId,
                    row.id(), true);
            progress.responded(store.requireClaim(claim.id(), null, false), date, row.reference());
            touched.add(claim.id());
            decided++;
        }
        for (UUID claimId : touched) {
            progress.evaluate(claimId);
        }
        return decided;
    }

    /** True when a line was already decided from this statement line (a re-run of the same file). */
    private boolean alreadyDecidedFrom(UUID statementLineId) {
        return store.jdbc().sql("select exists (select 1 from disputes.claim_line l where l.response_line_id = :id)")
                .param("id", statementLineId).query(Boolean.class).single();
    }

    private List<ResponseMatcher.Candidate> candidates(UUID entityId, UUID provider) {
        return store.jdbc().sql("""
                        select c.id, c.number, c.created_on, l.exception_id, commerce.fn_normalize_awb(e.awb) as awb,
                               l.claimed_minor
                        from disputes.claim c
                        join disputes.claim_line l on l.claim_id = c.id and l.released is null and l.decision is null
                        join disputes.exception_item e on e.id = l.exception_id
                        where c.entity_id = :entityId and c.provider_party_id = :provider
                          and c.state in ('SUBMITTED', 'ACKNOWLEDGED', 'ESCALATED', 'RESPONDED', 'NEGOTIATING')
                          and e.awb is not null
                        """)
                .param("entityId", entityId).param("provider", provider)
                .query((rs, n) -> new ResponseMatcher.Candidate(rs.getObject("id", UUID.class),
                        rs.getString("number"), rs.getObject("created_on", LocalDate.class),
                        rs.getObject("exception_id", UUID.class), rs.getString("awb"), rs.getLong("claimed_minor")))
                .list();
    }

    // --- recoveries (9.7, 9.8) ------------------------------------------------------------------------------------------

    @Transactional
    public RecoveryResult recordRecovery(UUID claimId, UUID entityId, int version, RecordRecoveryRequest request) {
        ClaimRow claim = store.requireClaim(claimId, entityId, true);
        Support.checkVersion(version, claim.version());
        boolean lump = request.kind() == RecoveryKind.LUMP_SUM;
        Set<ClaimState> allowed = lump ? SENT_OPEN : Set.of(ClaimState.RESPONDED, ClaimState.NEGOTIATING);
        if (!allowed.contains(claim.state())) {
            throw Transitions.illegal(claim.state().name(), "RECOVERY",
                    "A " + request.kind() + " cannot be recorded on a " + claim.state() + " claim.");
        }
        if (request.netMinor() + request.vatMinor() != request.amountMinor()) {
            throw Support.unprocessable("amount_mismatch", "The amount must equal net plus VAT.",
                    Map.of("netMinor", request.netMinor(), "vatMinor", request.vatMinor()));
        }
        if (!request.currency().equals(claim.currency())) {
            throw Support.unprocessable("currency_mismatch", "The recovery must be in the claim's currency "
                    + claim.currency() + ".", Map.of("currency", claim.currency()));
        }
        if (lump && request.allocations() != null && !request.allocations().isEmpty()) {
            throw Support.unprocessable("allocation_not_allowed",
                    "A lump sum is allocated by largest remainder; send no allocations.", Map.of());
        }
        List<LineRow> held = store.heldLines(claimId);
        Map<UUID, ExceptionRow> exceptions = store.lockExceptions(held.stream().map(LineRow::exceptionId).toList())
                .stream().collect(Collectors.toMap(ExceptionRow::id, Function.identity()));
        String providerCode = support.providerCode(claim.providerPartyId());
        String receivableKey = request.kind() == RecoveryKind.CREDIT_NOTE
                ? OpenItemKeys.creditNote(providerCode, request.documentNumber())
                : request.receivableKey() != null && !request.receivableKey().isBlank() ? request.receivableKey()
                : OpenItemKeys.claimRecovery(providerCode, claim.number());
        LocalDate today = support.today();
        UUID recoveryId = Ids.newId();

        if (lump) {
            return proposeLumpSum(claim, held, exceptions, request, receivableKey, recoveryId);
        }
        List<Share> shares = new ArrayList<>();
        if (request.allocations() == null || request.allocations().isEmpty()) {
            long outstanding = 0;
            for (LineRow line : held) {
                long open = outstanding(line, exceptions.get(line.exceptionId()));
                if (open > 0) {
                    shares.add(new Share(line.exceptionId(), open));
                    outstanding += open;
                }
            }
            if (outstanding != request.amountMinor() || outstanding == 0) {
                throw Support.conflict("allocation_required", "The amount differs from the outstanding accepted total "
                        + "of the claim; allocate it explicitly or record it as a lump sum.",
                        Map.of("outstandingMinor", outstanding));
            }
        } else {
            Map<UUID, LineRow> byException = held.stream().collect(Collectors.toMap(LineRow::exceptionId,
                    Function.identity()));
            Map<UUID, Long> merged = new LinkedHashMap<>();
            for (RecordRecoveryRequest.AllocationInput input : request.allocations()) {
                merged.merge(input.exceptionId(), input.amountMinor(), Long::sum);
            }
            long total = 0;
            for (Map.Entry<UUID, Long> entry : merged.entrySet()) {
                LineRow line = byException.get(entry.getKey());
                if (line == null || (line.decision() != ClaimLineDecision.ACCEPTED
                        && line.decision() != ClaimLineDecision.PARTIAL)) {
                    throw Support.conflict("allocation_target_invalid", "Allocations go only to ACCEPTED or PARTIAL "
                            + "lines of the claim.", Map.of("exceptionId", entry.getKey().toString()));
                }
                if (entry.getValue() > outstanding(line, exceptions.get(line.exceptionId()))) {
                    throw Support.conflict("over_recovery", "The allocation exceeds the accepted amount still open on "
                            + "the line.", Map.of("exceptionId", entry.getKey().toString()));
                }
                shares.add(new Share(entry.getKey(), entry.getValue()));
                total += entry.getValue();
            }
            // 9.7: the allocations take the whole recovery. One ClaimRecovered event posts what is allocated and
            // nothing allocates a remainder later, so an under-allocated recovery would leave provider money outside
            // the books (fix M1).
            if (total != request.amountMinor()) {
                throw Support.unprocessable("amount_mismatch", "The allocations must add up to the recovery amount.",
                        Map.of("allocatedMinor", total, "amountMinor", request.amountMinor()));
            }
        }
        requirePostable(shares.stream().map(Share::exceptionId).toList(), exceptions);
        insertRecovery(claim, recoveryId, request, receivableKey, RecoveryState.ALLOCATED, null, today);
        support.audit(claim.entityId(), "recovery.recorded", "recovery", recoveryId,
                "Recorded " + request.kind() + " " + request.documentNumber() + " of "
                        + Money.of(request.amountMinor(), claim.currency()).format() + " on claim " + claim.number(),
                Support.transition(null, RecoveryState.ALLOCATED, "claimId", claimId, "kind", request.kind(),
                        "documentNumber", request.documentNumber(), "amountMinor", request.amountMinor(),
                        "receivableKey", receivableKey));
        RecoveryRow recovery = store.recovery(recoveryId, true).orElseThrow();
        allocate(claim, recovery, shares, exceptions);
        progress.markRecovered(claim, false);
        progress.evaluate(claimId);
        store.touchClaim(claimId);
        return new RecoveryResult(recoveryId, false);
    }

    private static void requirePostable(List<UUID> ids, Map<UUID, ExceptionRow> exceptions) {
        for (UUID id : ids) {
            if (exceptions.get(id).component() == RecoveryComponent.GOODS) {
                throw Support.conflict("component_not_postable", "Goods recoveries cannot post until the ledger has "
                        + "a rule for them.", Map.of("exceptionId", id.toString()));
            }
        }
    }

    static long outstanding(LineRow line, ExceptionRow e) {
        if (line.decision() != ClaimLineDecision.ACCEPTED && line.decision() != ClaimLineDecision.PARTIAL) {
            return 0;
        }
        return Math.max(0, Math.min(line.acceptedMinor() - e.recoveredMinor(), e.claimableLeftMinor()));
    }

    private void insertRecovery(ClaimRow claim, UUID recoveryId, RecordRecoveryRequest request, String receivableKey,
            RecoveryState state, String proposed, LocalDate today) {
        try {
            store.jdbc().sql("""
                            insert into disputes.recovery (id, tenant_id, entity_id, claim_id, provider_party_id, kind,
                                state, document_number, document_date, currency, net_minor, vat_minor, amount_minor,
                                receivable_key, statement_id, statement_line_id, attachment_document_id,
                                proposed_allocations, recorded_on, recorded_by, note, version)
                            values (:id, :tenantId, :entityId, :claimId, :provider, :kind, :state, :number, :date,
                                    :currency, :net, :vat, :amount, :key, :statementId, :statementLineId,
                                    :attachment, cast(:proposed as jsonb), :today, :user, :note, 0)
                            """)
                    .param("id", recoveryId).param("tenantId", TenantContext.require())
                    .param("entityId", claim.entityId()).param("claimId", claim.id())
                    .param("provider", claim.providerPartyId()).param("kind", request.kind().name())
                    .param("state", state.name()).param("number", request.documentNumber().strip())
                    .param("date", request.documentDate()).param("currency", request.currency())
                    .param("net", request.netMinor()).param("vat", request.vatMinor())
                    .param("amount", request.amountMinor()).param("key", receivableKey)
                    .param("statementId", request.statementId()).param("statementLineId", request.statementLineId())
                    .param("attachment", request.attachmentDocumentId()).param("proposed", proposed)
                    .param("today", today).param("user", support.userId()).param("note", request.note()).update();
        } catch (DuplicateKeyException e) {
            throw Support.conflict("duplicate_document", "This provider document is already recorded.",
                    Map.of("documentNumber", request.documentNumber()));
        }
    }

    /**
     * Inserts allocations in exception-id order with their VAT split (9.9) and submits {@code ClaimRecovered}. The
     * trigger checks every running total (MZ007, MZ009).
     */
    private void allocate(ClaimRow claim, RecoveryRow recovery, List<Share> shares,
            Map<UUID, ExceptionRow> exceptions) {
        List<Share> sorted = shares.stream().filter(s -> s.amountMinor() > 0)
                .sorted(Comparator.comparing(Share::exceptionId)).toList();
        if (sorted.isEmpty()) {
            return;
        }
        List<Splits.Target> targets = sorted.stream().map(s -> {
            ExceptionRow e = exceptions.get(s.exceptionId());
            return new Splits.Target(e.id(), e.component(), e.exposureMinor(), e.exposureVatMinor(), s.amountMinor());
        }).toList();
        long total = sorted.stream().mapToLong(Share::amountMinor).sum();
        long[] vat = Splits.vat(targets, recovery.vatMinor(), total == recovery.amountMinor());
        LocalDate today = support.today();
        UUID user = support.userId();
        List<ClaimRecovered.Allocation> eventAllocations = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            Share share = sorted.get(i);
            ExceptionRow e = exceptions.get(share.exceptionId());
            store.jdbc().sql("""
                            insert into disputes.recovery_allocation (id, tenant_id, entity_id, recovery_id, claim_id,
                                exception_id, amount_minor, vat_minor, allocated_on, allocated_by)
                            values (:id, :tenantId, :entityId, :recoveryId, :claimId, :exceptionId, :amount, :vat,
                                    :today, :user)
                            """)
                    .param("id", Ids.newId()).param("tenantId", TenantContext.require())
                    .param("entityId", claim.entityId()).param("recoveryId", recovery.id())
                    .param("claimId", claim.id()).param("exceptionId", e.id()).param("amount", share.amountMinor())
                    .param("vat", vat[i]).param("today", today).param("user", user).update();
            eventAllocations.add(new ClaimRecovered.Allocation(e.id(), e.awb(), e.component(),
                    e.component() == RecoveryComponent.FEE ? e.feeType() : null, share.amountMinor(), vat[i],
                    e.component() == RecoveryComponent.FEE ? e.triggerDate() : null));
        }
        String providerCode = support.providerCode(claim.providerPartyId());
        ClaimRecovered event = new ClaimRecovered(recovery.id(), claim.id(), providerCode, recovery.kind(),
                recovery.documentDate(), recovery.receivableKey(), List.copyOf(eventAllocations), claim.currency());
        events.submit(BusinessEventDraft.of(claim.entityId(), BusinessEventTypes.CLAIM_RECOVERED,
                recovery.documentDate(), "disputes", "recovery", recovery.id(), event));
        support.audit(claim.entityId(), "recovery.allocated", "recovery", recovery.id(),
                "Allocated " + Money.of(total, claim.currency()).format() + " of " + recovery.kind() + " "
                        + recovery.documentNumber() + " to claim " + claim.number(),
                Support.transition(null, null, "claimId", claim.id(), "allocatedMinor", total,
                        "allocations", eventAllocations.size(), "eventKey", ClaimRecovered.eventKey(recovery.id())));
    }

    private RecoveryResult proposeLumpSum(ClaimRow claim, List<LineRow> held, Map<UUID, ExceptionRow> exceptions,
            RecordRecoveryRequest request, String receivableKey, UUID recoveryId) {
        boolean anyAccepted = held.stream().anyMatch(l -> outstanding(l, exceptions.get(l.exceptionId())) > 0);
        List<LineRow> weighted = new ArrayList<>();
        List<Long> weights = new ArrayList<>();
        for (LineRow line : held) {
            ExceptionRow e = exceptions.get(line.exceptionId());
            long weight = anyAccepted ? outstanding(line, e)
                    : line.decided() ? 0 : Math.max(0, Math.min(line.claimedMinor() - e.recoveredMinor(),
                    e.claimableLeftMinor()));
            if (weight > 0) {
                weighted.add(line);
                weights.add(weight);
            }
        }
        long totalWeight = weights.stream().mapToLong(Long::longValue).sum();
        if (totalWeight <= 0 || request.amountMinor() > totalWeight) {
            throw Support.conflict("amount_mismatch", "The lump sum exceeds what is outstanding on the claim.",
                    Map.of("outstandingMinor", totalWeight));
        }
        requirePostable(weighted.stream().map(LineRow::exceptionId).toList(), exceptions);
        long[] shares = Splits.lumpSum(request.amountMinor(), weights.stream().mapToLong(Long::longValue).toArray());
        List<Splits.Target> targets = new ArrayList<>();
        List<LineRow> chosen = new ArrayList<>();
        for (int i = 0; i < shares.length; i++) {
            if (shares[i] > 0) {
                ExceptionRow e = exceptions.get(weighted.get(i).exceptionId());
                targets.add(new Splits.Target(e.id(), e.component(), e.exposureMinor(), e.exposureVatMinor(),
                        shares[i]));
                chosen.add(weighted.get(i));
            }
        }
        long[] vat = Splits.vat(targets, request.vatMinor(), true);
        ArrayNode proposal = support.json.createArrayNode();
        for (int i = 0; i < targets.size(); i++) {
            ObjectNode item = proposal.addObject();
            item.put("exceptionId", targets.get(i).exceptionId().toString());
            item.put("lineNo", chosen.get(i).lineNo());
            item.put("amountMinor", targets.get(i).amountMinor());
            item.put("vatMinor", vat[i]);
        }
        LocalDate today = support.today();
        insertRecovery(claim, recoveryId, request, receivableKey, RecoveryState.PENDING_APPROVAL,
                support.json.writeValueAsString(proposal), today);
        support.audit(claim.entityId(), "recovery.lump_sum_proposed", "recovery", recoveryId,
                "Proposed the allocation of lump sum " + request.documentNumber() + " ("
                        + Money.of(request.amountMinor(), claim.currency()).format() + ") on claim " + claim.number(),
                Support.transition(null, RecoveryState.PENDING_APPROVAL, "claimId", claim.id(),
                        "amountMinor", request.amountMinor(), "lines", targets.size()));
        store.touchClaim(claim.id());
        ObjectNode payload = support.json.createObjectNode();
        payload.put("recoveryId", recoveryId.toString());
        payload.put("claimId", claim.id().toString());
        payload.put("claimNumber", claim.number());
        payload.set("allocations", proposal);
        if (!store.hasActivePolicy(claim.entityId(), ApprovalSubjectTypes.LUMP_SUM_ALLOCATION, today)) {
            throw Support.conflict("approval_policy_missing", "No approval policy covers lump-sum allocations for "
                    + "this entity.", Map.of("subjectType", ApprovalSubjectTypes.LUMP_SUM_ALLOCATION));
        }
        ApprovalRef ref = approvals.open(new OpenApproval(claim.entityId(), ApprovalSubjectTypes.LUMP_SUM_ALLOCATION,
                recoveryId, support.userId(), Money.of(request.amountMinor(), claim.currency()),
                "Lump sum " + Money.of(request.amountMinor(), claim.currency()).format() + " for claim "
                        + claim.number(), payload));
        store.jdbc().sql("update disputes.recovery set approval_request_id = :approval, updated_at = :now where id = :id")
                .param("approval", ref.requestId()).param("now", store.now()).param("id", recoveryId).update();
        RecoveryRow after = store.recovery(recoveryId, false).orElseThrow();
        return new RecoveryResult(recoveryId, after.state() == RecoveryState.PENDING_APPROVAL);
    }

    /** LUMP_SUM_ALLOCATION about to be approved: the claim must still take it. */
    void lumpSumCheck(ApprovalRequestView request) {
        RecoveryRow recovery = store.recovery(request.subjectId(), false).orElse(null);
        if (recovery == null || recovery.state() != RecoveryState.PENDING_APPROVAL) {
            throw Support.conflict("stale_subject", "The lump sum is no longer pending.", Map.of());
        }
        ClaimRow claim = store.requireClaim(recovery.claimId(), null, false);
        if (!SENT_OPEN.contains(claim.state())) {
            throw Support.conflict("stale_subject", "The claim of this lump sum is " + claim.state() + " now.",
                    Map.of("claimState", claim.state().name()));
        }
    }

    /** LUMP_SUM_ALLOCATION approved (9.8): decide the proposed lines still undecided, allocate, settle. */
    void lumpSumApproved(ApprovalRequestView request) {
        RecoveryRow recovery = store.recovery(request.subjectId(), true).orElse(null);
        if (recovery == null || recovery.state() != RecoveryState.PENDING_APPROVAL) {
            return;
        }
        ClaimRow claim = store.requireClaim(recovery.claimId(), null, true);
        if (!SENT_OPEN.contains(claim.state())) {
            return;
        }
        Map<UUID, LineRow> held = store.heldLines(claim.id()).stream().collect(Collectors.toMap(LineRow::exceptionId,
                Function.identity()));
        Map<UUID, Long> proposed = new LinkedHashMap<>();
        LocalDate today = support.today();
        boolean decidedAny = false;
        for (JsonNode item : recovery.proposedAllocations()) {
            UUID exceptionId = UUID.fromString(item.path("exceptionId").asString());
            long amount = item.path("amountMinor").asLong();
            LineRow line = held.get(exceptionId);
            if (line == null || amount <= 0) {
                continue;
            }
            if (!line.decided()) {
                progress.decide(claim, line, amount, null, today, "LUMP_SUM", null, null, false);
                decidedAny = true;
            }
            proposed.put(exceptionId, amount);
        }
        if (decidedAny) {
            claim = progress.responded(claim, today, null);
        }
        store.jdbc().sql("""
                        update disputes.recovery set state = 'ALLOCATED', approval_request_id = :approval,
                            version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("approval", request.id()).param("now", store.now()).param("id", recovery.id()).update();
        Map<UUID, ExceptionRow> exceptions = store.lockExceptions(List.copyOf(proposed.keySet())).stream()
                .collect(Collectors.toMap(ExceptionRow::id, Function.identity()));
        Map<UUID, LineRow> after = store.heldLines(claim.id()).stream().collect(Collectors.toMap(LineRow::exceptionId,
                Function.identity()));
        List<Share> shares = new ArrayList<>();
        for (Map.Entry<UUID, Long> entry : proposed.entrySet()) {
            long open = outstanding(after.get(entry.getKey()), exceptions.get(entry.getKey()));
            shares.add(new Share(entry.getKey(), Math.min(entry.getValue(), open)));
        }
        allocate(claim, store.recovery(recovery.id(), true).orElseThrow(), shares, exceptions);
        progress.markRecovered(claim, false);
        progress.evaluate(claim.id());
        store.touchClaim(claim.id());
    }

    /** LUMP_SUM_ALLOCATION rejected or cancelled: the recovery is REJECTED. */
    void lumpSumRejected(ApprovalRequestView request, String reason) {
        RecoveryRow recovery = store.recovery(request.subjectId(), true).orElse(null);
        if (recovery == null || recovery.state() != RecoveryState.PENDING_APPROVAL) {
            return;
        }
        store.jdbc().sql("""
                        update disputes.recovery set state = 'REJECTED', version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("now", store.now()).param("id", recovery.id()).update();
        support.audit(recovery.entityId(), "recovery.lump_sum_rejected", "recovery", recovery.id(),
                "The allocation of lump sum " + recovery.documentNumber() + " was rejected",
                Support.transition(RecoveryState.PENDING_APPROVAL, RecoveryState.REJECTED, "reason", reason,
                        "approvalRequestId", request.id()));
        store.touchClaim(recovery.claimId());
    }

    // --- accept rejection (10.10) ---------------------------------------------------------------------------------------

    @Transactional
    public UUID acceptRejection(UUID claimId, UUID entityId, int version, UUID exceptionId, String note) {
        ClaimRow claim = store.requireClaim(claimId, entityId, true);
        Support.checkVersion(version, claim.version());
        LineRow line = store.heldLines(claimId).stream().filter(l -> l.exceptionId().equals(exceptionId)).findFirst()
                .orElseThrow(() -> DomainException.notFound("Claim line", exceptionId));
        if ((line.decision() != ClaimLineDecision.REJECTED && line.decision() != ClaimLineDecision.PARTIAL)
                || line.refusalAccepted()) {
            throw Transitions.illegal(line.decision() == null ? "UNDECIDED" : line.decision().name(),
                    "REJECTION_ACCEPTED", "Only a rejected or partial line whose refusal is not accepted yet can be "
                            + "accepted.");
        }
        UUID user = support.userId();
        store.jdbc().sql("""
                        update disputes.claim_line
                        set rejection_accepted_by = :user, rejection_accepted_on = :today, rejection_note = :note,
                            updated_at = :now
                        where id = :id
                        """)
                .param("user", user).param("today", support.today()).param("note", note).param("now", store.now())
                .param("id", line.id()).update();
        ExceptionRow e = store.requireException(exceptionId, null, false);
        support.audit(claim.entityId(), "claim.rejection_accepted", "claim", claimId,
                "Accepted the provider's " + line.decision().name().toLowerCase() + " of " + e.label() + " on claim "
                        + claim.number(),
                Support.transition(null, null, "exceptionId", exceptionId, "decision", line.decision(),
                        "reasonCode", line.reasonCode(), "refusedMinor", line.claimedMinor() - line.acceptedMinor(),
                        "note", note));
        progress.markRecovered(claim, false);
        progress.evaluate(claimId);
        store.touchClaim(claimId);
        return claimId;
    }

    // --- escalation (9.11 step 4) ---------------------------------------------------------------------------------------

    /** Escalates SUBMITTED and ACKNOWLEDGED claims of the scope whose response is overdue at {@code asOf}. */
    int escalate(LocalDate asOf, UUID entityId) {
        List<UUID> due = store.jdbc().sql("""
                        select c.id from disputes.claim c
                        where c.entity_id = :entityId and c.state in ('SUBMITTED', 'ACKNOWLEDGED')
                          and c.response_due_on < :asOf
                        order by c.id
                        """)
                .param("entityId", entityId).param("asOf", asOf).query(UUID.class).list();
        int escalated = 0;
        for (UUID id : due) {
            ClaimRow claim = store.requireClaim(id, null, true);
            if (claim.state() != ClaimState.SUBMITTED && claim.state() != ClaimState.ACKNOWLEDGED) {
                continue;
            }
            LocalDate escalatedOn = addBusinessDays(claimCalendar(claim), claim.responseDueOn(), 1);
            store.jdbc().sql("""
                            update disputes.claim set state = 'ESCALATED', escalated_on = :on, version = version + 1,
                                updated_at = :now
                            where id = :id
                            """)
                    .param("on", escalatedOn).param("now", store.now()).param("id", id).update();
            if (claim.recipientEmail() != null) {
                outbox.queueEmail(new EmailMessage(claim.entityId(), List.of(claim.recipientEmail()),
                        "Reminder: claim " + claim.number(),
                        "Claim " + claim.number() + " was due for an answer on " + claim.responseDueOn()
                                + ". Please send your decision per AWB.\n\n"
                                + "تذكير: كان موعد الرد على المطالبة " + claim.number() + " هو "
                                + claim.responseDueOn() + ".\n",
                        List.of(), "claim", id));
            }
            support.auditRule(claim.entityId(), "claim.escalated", "claim", id,
                    "Claim " + claim.number() + " escalated: no answer by " + claim.responseDueOn(),
                    Support.transition(claim.state(), ClaimState.ESCALATED, "responseDueOn", claim.responseDueOn(),
                            "escalatedOn", escalatedOn, "asOf", asOf));
            escalated++;
        }
        return escalated;
    }

    // --- helpers --------------------------------------------------------------------------------------------------------

    UUID claimCalendar(ClaimRow claim) {
        return store.jdbc().sql("""
                        select e.calendar_id from disputes.claim_line l
                        join disputes.exception_item e on e.id = l.exception_id
                        where l.claim_id = :id order by l.line_no limit 1
                        """)
                .param("id", claim.id()).query(UUID.class).optional()
                .orElseGet(() -> store.entityCalendar(claim.entityId()));
    }

    LocalDate addBusinessDays(UUID calendar, LocalDate date, int days) {
        return store.jdbc().sql("select platform_add_business_days(:calendar, :date, :days)")
                .param("calendar", calendar).param("date", date).param("days", days).query(LocalDate.class).single();
    }

    static DomainException linesInvalid(List<InvalidLine> invalid) {
        List<Map<String, String>> items = invalid.stream()
                .map(i -> Map.of("exceptionId", i.exceptionId().toString(), "reason", i.reason())).toList();
        return Support.conflict("claim_lines_invalid", "Some exceptions cannot be claimed: "
                + invalid.stream().map(InvalidLine::reason).distinct().collect(Collectors.joining(", ")) + ".",
                Map.of("invalid", items));
    }
}
