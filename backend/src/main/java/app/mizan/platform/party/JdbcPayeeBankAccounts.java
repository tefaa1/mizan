package app.mizan.platform.party;

import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.FieldCipher;
import app.mizan.platform.security.Permission;
import app.mizan.platform.security.SystemUsers;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.time.ClockAdvanceListener;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link PayeeBankAccounts} on {@code public.party_bank_account} (V161), the BANK_ACCOUNT approval handler (r2a 7.4) and
 * job {@code platform.bank-account-cooling-off} (enqueued on every clock advance).
 */
@Component
class JdbcPayeeBankAccounts implements PayeeBankAccounts, ApprovalSubjectHandler, JobHandler, ClockAdvanceListener {

    static final String IBAN_FIELD = "party_bank_account.iban";
    static final String COOLING_OFF_JOB = "platform.bank-account-cooling-off";
    private static final Set<String> PENDING = Set.of("REQUESTED", "VERIFIED", "APPROVED", "COOLING_OFF");

    private static final String SELECT = """
            select b.id, b.party_id, b.currency, b.bank_name, b.bic, b.account_holder_name, b.iban_last4, b.state,
                   b.origin, b.requested_at, b.verified_by, b.approved_by, b.cooling_off_until, b.activated_on,
                   b.retired_on, b.replaces_account_id, b.letter_document_id, b.approval_request_id, b.version
            from party_bank_account b
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final FieldCipher cipher;
    private final Approvals approvals;
    private final LegalEntities entities;
    private final BusinessCalendar calendar;
    private final AppClock clock;
    private final AuditLog audit;
    private final CurrentUser currentUser;
    private final SystemUsers systemUsers;
    private final JobQueue jobs;

    JdbcPayeeBankAccounts(JdbcClient jdbc, JsonMapper json, FieldCipher cipher, Approvals approvals,
            LegalEntities entities, BusinessCalendar calendar, AppClock clock, AuditLog audit, CurrentUser currentUser,
            SystemUsers systemUsers, JobQueue jobs) {
        this.jdbc = jdbc;
        this.json = json;
        this.cipher = cipher;
        this.approvals = approvals;
        this.entities = entities;
        this.calendar = calendar;
        this.clock = clock;
        this.audit = audit;
        this.currentUser = currentUser;
        this.systemUsers = systemUsers;
        this.jobs = jobs;
    }

    // --- commands --------------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public BankAccountView propose(UUID partyId, NewBankAccount account, String origin, UUID letterDocumentId) {
        UUID tenantId = TenantContext.require();
        PartyRow party = party(partyId);
        String iban = validIban(account);
        String currency = currency(account);
        boolean pending = jdbc.sql("""
                        select count(*) from party_bank_account
                        where tenant_id = :t and party_id = :p and state in ('REQUESTED','VERIFIED','APPROVED','COOLING_OFF')
                        """)
                .param("t", tenantId).param("p", partyId).query(Long.class).single() > 0;
        if (pending) {
            throw new DomainException("bank_change_pending", "A bank-detail change of this party is already pending.",
                    HttpStatus.CONFLICT);
        }
        UUID replaces = jdbc.sql("""
                        select id from party_bank_account
                        where tenant_id = :t and party_id = :p and currency = :c and state = 'ACTIVE'
                        """)
                .param("t", tenantId).param("p", partyId).param("c", currency).query(UUID.class).optional()
                .orElse(null);
        UUID id = Ids.newId();
        UUID requester = currentUser.userId();
        insert(id, tenantId, partyId, account, iban, currency, "REQUESTED", origin, requester, letterDocumentId,
                replaces, null);
        LegalEntity entity = entities.primary();
        ObjectNode payload = json.createObjectNode();
        payload.put("partyId", partyId.toString());
        payload.put("partyName", party.name());
        payload.put("bankName", account.bankName());
        payload.put("ibanLast4", Iban.last4(iban));
        payload.put("currency", currency);
        payload.put("origin", origin);
        ApprovalRef ref = approvals.open(new OpenApproval(entity.id(), ApprovalSubjectTypes.BANK_ACCOUNT, id, requester,
                null, "Bank details change for " + party.name() + " (" + account.bankName() + ", IBAN ending "
                        + Iban.last4(iban) + ")", payload, partyId, null));
        jdbc.sql("update party_bank_account set approval_request_id = :r where tenant_id = :t and id = :id")
                .param("r", ref.requestId()).param("t", tenantId).param("id", id).update();
        audit.recordForEntity(entity.id(), "bankaccount.requested", "party_bank_account", id.toString(),
                "Requested new bank details for " + party.name() + " (IBAN ending " + Iban.last4(iban) + ")",
                data(id, partyId, Map.of("origin", origin, "approvalRequestId", ref.requestId().toString())));
        return find(id).orElseThrow();
    }

    @Override
    @Transactional
    public BankAccountView stop(UUID partyId, UUID accountId, String reason, int expectedVersion) {
        BankAccountView account = lock(accountId);
        if (!account.partyId().equals(partyId)) {
            throw DomainException.notFound("Bank account", accountId);
        }
        if (account.version() != expectedVersion) {
            throw Problems.staleVersion(account.version());
        }
        if (!Set.of("REQUESTED", "VERIFIED", "COOLING_OFF").contains(account.state())) {
            throw invalidTransition(account.state(), "REJECTED");
        }
        if (reason == null || reason.isBlank()) {
            throw DomainException.badRequest("reason_required", "Say why you stop the change.");
        }
        reject(account, currentUser.userId(), reason.strip());
        approvals.findPending(ApprovalSubjectTypes.BANK_ACCOUNT, accountId)
                .ifPresent(request -> approvals.cancel(request.id(), "Bank-detail change stopped: " + reason.strip()));
        audit.record("bankaccount.stopped", "party_bank_account", accountId.toString(),
                "Stopped the pending bank-detail change", data(accountId, partyId, Map.of("reason", reason.strip())));
        return find(accountId).orElseThrow();
    }

    @Override
    @Transactional
    public BankAccountView importOpening(UUID partyId, NewBankAccount account, LocalDate activatedOn) {
        UUID tenantId = TenantContext.require();
        party(partyId);
        String iban = validIban(account);
        UUID id = Ids.newId();
        insert(id, tenantId, partyId, account, iban, currency(account), "ACTIVE", "OPENING", systemUsers.id(), null,
                null, activatedOn);
        audit.record(Actor.system(), "bankaccount.opening_imported", "party_bank_account", id.toString(),
                "Imported the opening bank account (IBAN ending " + Iban.last4(iban) + ")",
                data(id, partyId, Map.of()));
        return find(id).orElseThrow();
    }

    @Override
    @Transactional(readOnly = true)
    public List<BankAccountView> list(UUID partyId) {
        return jdbc.sql(SELECT + "where b.tenant_id = :t and b.party_id = :p order by b.requested_at desc")
                .param("t", TenantContext.require()).param("p", partyId).query(this::view).list();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BankAccountView> find(UUID accountId) {
        return jdbc.sql(SELECT + "where b.tenant_id = :t and b.id = :id")
                .param("t", TenantContext.require()).param("id", accountId).query(this::view).optional();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PayeeAccount> active(UUID partyId, String currency) {
        return jdbc.sql("""
                        select id, party_id, currency, bank_name, bic, account_holder_name, iban_ciphertext
                        from party_bank_account
                        where tenant_id = :t and party_id = :p and currency = :c and state = 'ACTIVE'
                        """)
                .param("t", TenantContext.require()).param("p", partyId).param("c", currency)
                .query((rs, n) -> new PayeeAccount(rs.getObject("id", UUID.class),
                        rs.getObject("party_id", UUID.class), rs.getString("currency").strip(),
                        rs.getString("bank_name"), rs.getString("bic"), rs.getString("account_holder_name"),
                        cipher.decryptString(IBAN_FIELD, rs.getBytes("iban_ciphertext"))))
                .optional();
    }

    @Override
    @Transactional
    public int activateDue(LocalDate today) {
        UUID tenantId = TenantContext.require();
        List<BankAccountView> due = jdbc.sql(SELECT + """
                        where b.tenant_id = :t and b.state = 'COOLING_OFF' and b.cooling_off_until <= :today
                        order by b.cooling_off_until, b.id for update of b
                        """)
                .param("t", tenantId).param("today", Date.valueOf(today)).query(this::view).list();
        for (BankAccountView account : due) {
            activate(account, today);
        }
        return due.size();
    }

    private void activate(BankAccountView account, LocalDate today) {
        UUID tenantId = TenantContext.require();
        List<UUID> retired = jdbc.sql("""
                        update party_bank_account set state = 'RETIRED', retired_on = :today, version = version + 1
                        where tenant_id = :t and party_id = :p and currency = :c and state = 'ACTIVE'
                        returning id
                        """)
                .param("today", Date.valueOf(today)).param("t", tenantId).param("p", account.partyId())
                .param("c", account.currency()).query(UUID.class).list();
        jdbc.sql("""
                        update party_bank_account set state = 'ACTIVE', activated_on = :today, version = version + 1
                        where tenant_id = :t and id = :id
                        """)
                .param("today", Date.valueOf(today)).param("t", tenantId).param("id", account.id()).update();
        for (UUID old : retired) {
            audit.record(Actor.system(), "bankaccount.retired", "party_bank_account", old.toString(),
                    "Retired the bank account replaced by IBAN ending " + account.ibanLast4(),
                    data(old, account.partyId(), Map.of("replacedBy", account.id().toString())));
        }
        audit.record(Actor.system(), "bankaccount.activated", "party_bank_account", account.id().toString(),
                "Activated the new bank account (IBAN ending " + account.ibanLast4() + ")",
                data(account.id(), account.partyId(), Map.of("activatedOn", today.toString())));
    }

    // --- approval handler ------------------------------------------------------------------------------------------

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.BANK_ACCOUNT;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.BANKACCOUNTS_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        BankAccountView account = find(request.subjectId())
                .orElseThrow(() -> DomainException.notFound("Bank account", request.subjectId()));
        String expected = request.currentLevel() == 0 ? "REQUESTED" : "VERIFIED";
        if (!expected.equals(account.state())) {
            throw invalidTransition(account.state(), request.currentLevel() == 0 ? "VERIFIED" : "APPROVED");
        }
    }

    @Override
    public void onLevelApproved(ApprovalRequestView request, UUID deciderId, int level, JsonNode evidence) {
        if (level != 1) {
            return;
        }
        BankAccountView account = lock(request.subjectId());
        String onFile = jdbc.sql("select settings #>> '{payables,callbackPhone}' from party where tenant_id = :t and id = :p")
                .param("t", TenantContext.require()).param("p", account.partyId()).query(String.class).optional()
                .orElse(null);
        String given = evidence == null ? null : evidence.path("callBackNumber").asString(null);
        if (onFile == null || given == null || !digits(onFile).equals(digits(given))) {
            throw new DomainException("callback_number_not_on_file", "Call back on the number in the vendor master ("
                    + (onFile == null ? "none on file" : onFile) + "), never one from the request.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        ObjectNode callback = (ObjectNode) evidence.deepCopy();
        callback.put("numberSource", "VENDOR_MASTER");
        jdbc.sql("""
                        update party_bank_account
                        set state = 'VERIFIED', verified_by = :by, verified_at = :at, callback = cast(:cb as jsonb),
                            version = version + 1
                        where tenant_id = :t and id = :id
                        """)
                .param("by", deciderId).param("at", Timestamp.from(clock.instant()))
                .param("cb", json.writeValueAsString(callback)).param("t", TenantContext.require())
                .param("id", account.id()).update();
        audit.record("bankaccount.verified", "party_bank_account", account.id().toString(),
                "Verified the bank details by call-back to " + onFile,
                data(account.id(), account.partyId(), Map.of("callBackNumber", given)));
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        BankAccountView account = lock(request.subjectId());
        LocalDate today = clock.today();
        int days = entities.find(request.entityId()).map(LegalEntity::settings)
                .map(s -> s.path("payables").path("bankChangeCoolingOffBusinessDays").asInt(2)).orElse(2);
        LocalDate until = days <= 0 ? today : calendar.addBusinessDays(request.entityId(), today, days);
        jdbc.sql("""
                        update party_bank_account
                        set state = :state, approved_by = :by, approved_at = :at, cooling_off_until = :until,
                            version = version + 1
                        where tenant_id = :t and id = :id
                        """)
                .param("state", days <= 0 ? "APPROVED" : "COOLING_OFF").param("by", finalApproverId)
                .param("at", Timestamp.from(clock.instant())).param("until", Date.valueOf(until))
                .param("t", TenantContext.require()).param("id", account.id()).update();
        audit.record("bankaccount.approved", "party_bank_account", account.id().toString(),
                "Approved the bank details; active from " + until,
                data(account.id(), account.partyId(), Map.of("coolingOffUntil", until.toString())));
        if (days <= 0) {
            activate(find(account.id()).orElseThrow(), today);
        }
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        BankAccountView account = lock(request.subjectId());
        reject(account, deciderId, reason);
        audit.record("bankaccount.rejected", "party_bank_account", account.id().toString(),
                "Rejected the bank details: " + reason, data(account.id(), account.partyId(), Map.of("reason", reason)));
    }

    @Override
    public void onReturned(ApprovalRequestView request, UUID deciderId, String reason) {
        onRejected(request, deciderId, reason);
    }

    // --- job --------------------------------------------------------------------------------------------------------

    @Override
    public String type() {
        return COOLING_OFF_JOB;
    }

    @Override
    public void handle(JsonNode payload) {
        activateDue(clock.today());
    }

    @Override
    public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
        jobs.enqueueOnce(COOLING_OFF_JOB, COOLING_OFF_JOB + ":" + to, new CoolingOffSweep(tenantId, to));
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private record PartyRow(UUID id, String kind, String name) {
    }

    private PartyRow party(UUID partyId) {
        PartyRow party = jdbc.sql("select id, kind, name_en from party where tenant_id = :t and id = :id")
                .param("t", TenantContext.require()).param("id", partyId)
                .query((rs, n) -> new PartyRow(rs.getObject("id", UUID.class), rs.getString("kind"),
                        rs.getString("name_en")))
                .optional()
                .orElseThrow(() -> DomainException.notFound("Party", partyId));
        if (!Set.of("SUPPLIER", "EMPLOYEE").contains(party.kind())) {
            throw new DomainException("invalid_party_kind", "Only suppliers and employees hold payee bank accounts.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        return party;
    }

    private static String validIban(NewBankAccount account) {
        if (account == null || account.bankName() == null || account.bankName().isBlank()
                || account.accountHolderName() == null || account.accountHolderName().isBlank()) {
            throw new DomainException("invalid_bank_account", "Bank name, account holder and IBAN are required.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        if (account.bic() != null && !account.bic().isBlank()
                && !account.bic().strip().toUpperCase(Locale.ROOT).matches("^[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?$")) {
            throw new DomainException("invalid_bic", "The BIC is not valid.", HttpStatus.UNPROCESSABLE_CONTENT);
        }
        return Iban.parse(account.iban()).orElseThrow(() -> new DomainException("invalid_iban",
                "The IBAN is not valid (country length or check digits).", HttpStatus.UNPROCESSABLE_CONTENT));
    }

    private static String currency(NewBankAccount account) {
        String currency = account.currency() == null ? "" : account.currency().strip().toUpperCase(Locale.ROOT);
        if (!currency.matches("^[A-Z]{3}$")) {
            throw DomainException.badRequest("invalid_currency", "currency is an ISO 4217 code.");
        }
        return currency;
    }

    private void insert(UUID id, UUID tenantId, UUID partyId, NewBankAccount account, String iban, String currency,
            String state, String origin, UUID requester, UUID letter, UUID replaces, LocalDate activatedOn) {
        jdbc.sql("""
                        insert into party_bank_account (id, tenant_id, party_id, currency, bank_name, bic,
                            account_holder_name, iban_ciphertext, iban_key_id, iban_hmac, iban_last4, state, origin,
                            requested_by, requested_at, letter_document_id, replaces_account_id, activated_on)
                        values (:id, :t, :p, :c, :bank, :bic, :holder, :ct, :keyId, :hmac, :last4, :state, :origin,
                                :by, :at, :letter, :replaces, :activatedOn)
                        """)
                .param("id", id).param("t", tenantId).param("p", partyId).param("c", currency)
                .param("bank", account.bankName().strip())
                .param("bic", account.bic() == null || account.bic().isBlank() ? null
                        : account.bic().strip().toUpperCase(Locale.ROOT))
                .param("holder", account.accountHolderName().strip())
                .param("ct", cipher.encrypt(IBAN_FIELD, iban)).param("keyId", cipher.keyId())
                .param("hmac", cipher.blindIndex(IBAN_FIELD, iban)).param("last4", Iban.last4(iban))
                .param("state", state).param("origin", origin).param("by", requester)
                .param("at", Timestamp.from(clock.instant())).param("letter", letter).param("replaces", replaces)
                .param("activatedOn", activatedOn == null ? null : Date.valueOf(activatedOn))
                .update();
    }

    private void reject(BankAccountView account, UUID by, String reason) {
        jdbc.sql("""
                        update party_bank_account
                        set state = 'REJECTED', rejected_by = :by, rejection_reason = :reason, version = version + 1
                        where tenant_id = :t and id = :id
                        """)
                .param("by", by).param("reason", reason).param("t", TenantContext.require()).param("id", account.id())
                .update();
    }

    private BankAccountView lock(UUID accountId) {
        return jdbc.sql(SELECT + "where b.tenant_id = :t and b.id = :id for update of b")
                .param("t", TenantContext.require()).param("id", accountId).query(this::view).optional()
                .orElseThrow(() -> DomainException.notFound("Bank account", accountId));
    }

    private static DomainException invalidTransition(String from, String to) {
        return new DomainException("invalid_transition", "The bank account is " + from + "; it cannot become " + to
                + ".", HttpStatus.CONFLICT, Map.of("from", from, "to", to));
    }

    private static String digits(String phone) {
        return phone.replaceAll("[^0-9]", "");
    }

    private static Map<String, Object> data(UUID id, UUID partyId, Map<String, ?> extra) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("accountId", id.toString());
        data.put("partyId", partyId.toString());
        data.putAll(extra);
        return data;
    }

    private BankAccountView view(ResultSet rs, int n) throws SQLException {
        OffsetDateTime requested = rs.getObject("requested_at", OffsetDateTime.class);
        return new BankAccountView(rs.getObject("id", UUID.class), rs.getObject("party_id", UUID.class),
                rs.getString("currency").strip(), rs.getString("bank_name"), rs.getString("bic"),
                rs.getString("account_holder_name"), rs.getString("iban_last4"), rs.getString("state"),
                rs.getString("origin"), requested == null ? null : requested.toInstant(),
                rs.getObject("verified_by", UUID.class), rs.getObject("approved_by", UUID.class),
                rs.getObject("cooling_off_until", LocalDate.class), rs.getObject("activated_on", LocalDate.class),
                rs.getObject("retired_on", LocalDate.class), rs.getObject("replaces_account_id", UUID.class),
                rs.getObject("letter_document_id", UUID.class), rs.getObject("approval_request_id", UUID.class),
                rs.getInt("version"));
    }
}
