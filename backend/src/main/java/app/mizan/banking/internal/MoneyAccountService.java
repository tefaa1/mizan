package app.mizan.banking.internal;

import app.mizan.banking.MoneyAccountDetails;
import app.mizan.banking.MoneyAccountKind;
import app.mizan.banking.MoneyAccountSetup;
import app.mizan.banking.MoneyAccountState;
import app.mizan.banking.MoneyAccountView;
import app.mizan.banking.MoneyAccounts;
import app.mizan.banking.NewMoneyAccount;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Money accounts (docs/spec/banking.md 3.1, 4.4). */
@Service
class MoneyAccountService implements MoneyAccounts {

    static final String COLUMNS = """
            m.id, m.entity_id, m.code, m.kind, m.name, m.bank_party_id, m.bank_name, m.currency, m.iban_last4,
            m.account_ref, m.ledger_account_id, m.opening_balance_minor, m.opening_date, m.state, m.last_statement_id,
            m.last_statement_end_date, m.last_closing_balance_minor, m.statement_gap_minor, m.version""";

    private static final Pattern CODE = Pattern.compile("^[A-Z0-9][A-Z0-9_-]{0,31}$");

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final AppClock clock;

    MoneyAccountService(JdbcClient jdbc, AuditLog audit, AppClock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    @Transactional
    public MoneyAccountView create(NewMoneyAccount account, UUID actorUserId) {
        UUID tenantId = TenantContext.require();
        if (!CODE.matcher(account.code()).matches()) {
            throw new DomainException("invalid_money_account", "The code must be 1-32 capital letters, digits, - or _.",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        boolean bankAccount = jdbc.sql("""
                        select count(*) from ledger.v_account a
                        where a.id = :id and a.entity_id = :entity and a.is_postable and a.is_active
                          and not a.is_control and a.type = 'ASSET'
                          and (a.currency is null or a.currency = :currency)
                        """)
                .param("id", account.ledgerAccountId())
                .param("entity", account.entityId())
                .param("currency", account.currency())
                .query(Long.class).single() > 0;
        if (!bankAccount) {
            throw new DomainException("ledger_account_not_bank", "The ledger account must be a postable, active asset "
                    + "account of the entity in the account's currency, and not a control account.",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
        boolean taken = jdbc.sql("select count(*) from banking.money_account where entity_id = :e and code = :code")
                .param("e", account.entityId()).param("code", account.code()).query(Long.class).single() > 0;
        if (taken) {
            throw DomainException.conflict("money_account_code_taken", "The entity already has a money account "
                    + account.code() + ".");
        }
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id,
                            bank_name, currency, iban_last4, account_ref, ledger_account_id, opening_balance_minor,
                            opening_date, created_at)
                        values (:id, :tenant, :entity, :code, :kind, :name, :bank, :bankName, :currency, :iban, :ref,
                            :ledger, :opening, :openingDate, :now)
                        """)
                .param("id", id)
                .param("tenant", tenantId)
                .param("entity", account.entityId())
                .param("code", account.code())
                .param("kind", account.kind().name())
                .param("name", account.name())
                .param("bank", account.bankPartyId())
                .param("bankName", account.bankName())
                .param("currency", account.currency())
                .param("iban", account.ibanLast4())
                .param("ref", account.accountRef())
                .param("ledger", account.ledgerAccountId())
                .param("opening", account.openingBalanceMinor())
                .param("openingDate", account.openingDate())
                .param("now", Sql.ts(clock.instant()))
                .update();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", account.code());
        data.put("kind", account.kind().name());
        data.put("currency", account.currency());
        data.put("ledgerAccountId", account.ledgerAccountId().toString());
        data.put("openingBalanceMinor", account.openingBalanceMinor());
        audit.recordForEntity(account.entityId(), actorUserId == null ? Actor.system() : Actor.human(actorUserId),
                "moneyaccount.created", "money_account", id.toString(), "Created money account " + account.code(),
                data);
        return find(id).orElseThrow();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<MoneyAccountView> find(UUID moneyAccountId) {
        return jdbc.sql("select " + COLUMNS + " from banking.money_account m where m.id = :id")
                .param("id", moneyAccountId)
                .query(MoneyAccountService::map)
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public List<MoneyAccountView> list(UUID entityId) {
        return jdbc.sql("select " + COLUMNS + " from banking.money_account m where m.entity_id = :e order by m.code")
                .param("e", entityId)
                .query(MoneyAccountService::map)
                .list();
    }

    // --- R2a (K1) ---------------------------------------------------------------------------------------------------

    static final String DETAIL_COLUMNS = COLUMNS + """
            , m.iban, m.bic, m.file_format, m.payment_floor_minor, m.first_cheque_number, m.custodian_user_id,
            m.settled_by_money_account_id, m.cash_balance_minor""";

    @Override
    @Transactional(readOnly = true)
    public Optional<MoneyAccountDetails> details(UUID moneyAccountId) {
        return jdbc.sql("select " + DETAIL_COLUMNS + " from banking.money_account m where m.id = :id")
                .param("id", moneyAccountId)
                .query(MoneyAccountService::mapDetails)
                .optional();
    }

    @Override
    @Transactional
    public MoneyAccountDetails upsert(UUID id, MoneyAccountSetup s, Integer expectedVersion, UUID actorUserId) {
        if (expectedVersion == null) {
            return createR2(id, s, actorUserId);
        }
        MoneyAccountDetails current = jdbc.sql("select " + DETAIL_COLUMNS
                        + " from banking.money_account m where m.id = :id for update")
                .param("id", id).query(MoneyAccountService::mapDetails).optional()
                .orElseThrow(() -> DomainException.notFound("money_account", id));
        MoneyAccountView a = current.account();
        if (s.entityId() != null && !s.entityId().equals(a.entityId())) {
            throw DomainException.notFound("money_account", id);
        }
        if (a.version() != expectedVersion) {
            throw Problems.staleVersion(a.version());
        }
        if ((s.code() != null && !s.code().equals(a.code())) || (s.kind() != null && s.kind() != a.kind())
                || (s.currency() != null && !s.currency().equals(a.currency()))) {
            throw invalid("code, kind and currency of a money account do not change");
        }
        if (a.state() == MoneyAccountState.CLOSED) {
            throw DomainException.conflict("money_account_closed", "The money account " + a.code() + " is closed.");
        }
        String iban = s.iban() != null ? normalizeIban(s.iban()) : current.iban();
        String fileFormat = s.fileFormat() != null ? s.fileFormat() : current.fileFormat();
        UUID custodian = s.custodianUserId() != null ? s.custodianUserId() : current.custodianUserId();
        UUID settledBy = s.settledByMoneyAccountId() != null ? s.settledByMoneyAccountId()
                : current.settledByMoneyAccountId();
        validateKindColumns(a.kind(), a.entityId(), fileFormat, custodian, settledBy, id);
        MoneyAccountState state = s.state() != null ? s.state() : a.state();
        jdbc.sql("""
                        update banking.money_account
                        set name = :name, bank_name = :bankName, account_ref = :ref, iban = :iban,
                            iban_last4 = :last4, bic = :bic, file_format = :format, payment_floor_minor = :floor,
                            first_cheque_number = :cheque, custodian_user_id = :custodian,
                            settled_by_money_account_id = :settledBy, state = :state, version = version + 1
                        where id = :id
                        """)
                .param("name", s.name() != null ? s.name() : a.name())
                .param("bankName", s.bankName() != null ? s.bankName() : a.bankName())
                .param("ref", s.accountRef() != null ? s.accountRef() : a.accountRef())
                .param("iban", iban)
                .param("last4", iban != null ? iban.substring(Math.max(0, iban.length() - 4)) : a.ibanLast4())
                .param("bic", s.bic() != null ? s.bic() : current.bic())
                .param("format", fileFormat)
                .param("floor", s.paymentFloorMinor() != null ? s.paymentFloorMinor() : current.paymentFloorMinor())
                .param("cheque", s.firstChequeNumber() != null ? s.firstChequeNumber() : current.firstChequeNumber())
                .param("custodian", custodian)
                .param("settledBy", settledBy)
                .param("state", state.name())
                .param("id", id)
                .update();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", a.code());
        data.put("state", state.name());
        audit.recordForEntity(a.entityId(), actorUserId == null ? Actor.system() : Actor.human(actorUserId),
                "moneyaccount.updated", "money_account", id.toString(),
                (state == MoneyAccountState.CLOSED && a.state() != state ? "Closed" : "Updated")
                        + " money account " + a.code(), data);
        return details(id).orElseThrow();
    }

    private MoneyAccountDetails createR2(UUID id, MoneyAccountSetup s, UUID actorUserId) {
        if (s.entityId() == null || s.code() == null || s.kind() == null || s.name() == null || s.currency() == null
                || s.ledgerAccountId() == null) {
            throw invalid("code, kind, name, currency and ledgerAccountId are required");
        }
        if (!CODE.matcher(s.code()).matches()) {
            throw invalid("The code must be 1-32 capital letters, digits, - or _.");
        }
        if (s.kind() == MoneyAccountKind.BANK && s.bankPartyId() == null) {
            throw invalid("A BANK account needs its bank party");
        }
        String type = s.kind() == MoneyAccountKind.CARD ? "LIABILITY" : "ASSET";
        boolean ledgerOk = jdbc.sql("""
                        select count(*) from ledger.v_account a
                        where a.id = :id and a.entity_id = :entity and a.is_postable and a.is_active
                          and not a.is_control and a.type = :type
                          and (a.currency is null or a.currency = :currency)
                        """)
                .param("id", s.ledgerAccountId()).param("entity", s.entityId()).param("type", type)
                .param("currency", s.currency())
                .query(Long.class).single() > 0;
        if (!ledgerOk) {
            throw new DomainException("ledger_account_not_bank", "The ledger account must be a postable, active "
                    + type.toLowerCase(java.util.Locale.ROOT) + " account of the entity in the account's currency, "
                    + "and not a control account.", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        validateKindColumns(s.kind(), s.entityId(), s.fileFormat(), s.custodianUserId(),
                s.settledByMoneyAccountId(), id);
        boolean taken = jdbc.sql("select count(*) from banking.money_account where entity_id = :e and code = :code")
                .param("e", s.entityId()).param("code", s.code()).query(Long.class).single() > 0;
        boolean idTaken = jdbc.sql("select count(*) from banking.money_account where id = :id")
                .param("id", id).query(Long.class).single() > 0;
        if (taken || idTaken) {
            throw DomainException.conflict("money_account_code_taken", "The entity already has a money account "
                    + s.code() + ".");
        }
        long opening = s.openingBalanceMinor() == null ? 0 : s.openingBalanceMinor();
        String iban = normalizeIban(s.iban());
        jdbc.sql("""
                        insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id,
                            bank_name, currency, iban_last4, account_ref, ledger_account_id, opening_balance_minor,
                            opening_date, created_at, iban, bic, file_format, payment_floor_minor, first_cheque_number,
                            custodian_user_id, settled_by_money_account_id, cash_balance_minor)
                        values (:id, :tenant, :entity, :code, :kind, :name, :bank, :bankName, :currency, :last4, :ref,
                            :ledger, :opening, :openingDate, :now, :iban, :bic, :format, :floor, :cheque, :custodian,
                            :settledBy, :cash)
                        """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", s.entityId())
                .param("code", s.code())
                .param("kind", s.kind().name())
                .param("name", s.name())
                .param("bank", s.bankPartyId())
                .param("bankName", s.bankName())
                .param("currency", s.currency())
                .param("last4", iban == null ? null : iban.substring(Math.max(0, iban.length() - 4)))
                .param("ref", s.accountRef())
                .param("ledger", s.ledgerAccountId())
                .param("opening", opening)
                .param("openingDate", s.openingDate() != null ? s.openingDate() : clock.today())
                .param("now", Sql.ts(clock.instant()))
                .param("iban", iban)
                .param("bic", s.bic())
                .param("format", s.fileFormat())
                .param("floor", s.paymentFloorMinor() == null ? 0L : s.paymentFloorMinor())
                .param("cheque", s.firstChequeNumber())
                .param("custodian", s.custodianUserId())
                .param("settledBy", s.settledByMoneyAccountId())
                .param("cash", s.kind() == MoneyAccountKind.CASH_BOX ? opening : 0L)
                .update();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", s.code());
        data.put("kind", s.kind().name());
        data.put("currency", s.currency());
        data.put("ledgerAccountId", s.ledgerAccountId().toString());
        data.put("openingBalanceMinor", opening);
        audit.recordForEntity(s.entityId(), actorUserId == null ? Actor.system() : Actor.human(actorUserId),
                "moneyaccount.created", "money_account", id.toString(), "Created money account " + s.code(), data);
        return details(id).orElseThrow();
    }

    private void validateKindColumns(MoneyAccountKind kind, UUID entityId, String fileFormat, UUID custodian,
            UUID settledBy, UUID self) {
        if (fileFormat != null && (kind != MoneyAccountKind.BANK
                || !(fileFormat.equals("PAIN_001") || fileFormat.equals("BANK_CSV")))) {
            throw invalid("fileFormat is PAIN_001 or BANK_CSV, for BANK accounts only");
        }
        if (kind == MoneyAccountKind.CASH_BOX && custodian == null) {
            throw invalid("A CASH_BOX needs its custodian (custodianUserId)");
        }
        if (settledBy != null) {
            boolean bank = kind == MoneyAccountKind.CARD && !settledBy.equals(self) && jdbc.sql("""
                            select count(*) from banking.money_account
                            where id = :id and entity_id = :e and kind = 'BANK'
                            """)
                    .param("id", settledBy).param("e", entityId).query(Long.class).single() > 0;
            if (!bank) {
                throw invalid("settledByMoneyAccountId names a BANK account of the entity, for CARD accounts only");
            }
        }
    }

    private static String normalizeIban(String iban) {
        if (iban == null || iban.isBlank()) {
            return null;
        }
        String compact = iban.replaceAll("\\s", "").toUpperCase(java.util.Locale.ROOT);
        if (!compact.matches("^[A-Z]{2}[0-9]{2}[A-Z0-9]{8,30}$")) {
            throw invalid("The IBAN is not well formed");
        }
        return compact;
    }

    private static DomainException invalid(String message) {
        return new DomainException("invalid_money_account", message, HttpStatus.UNPROCESSABLE_ENTITY);
    }

    static MoneyAccountDetails mapDetails(ResultSet rs, int row) throws SQLException {
        MoneyAccountView a = map(rs, row);
        return new MoneyAccountDetails(a, rs.getString("iban"), rs.getString("bic"), rs.getString("file_format"),
                rs.getLong("payment_floor_minor"), Sql.nullableLong(rs, "first_cheque_number"),
                rs.getObject("custodian_user_id", UUID.class), rs.getObject("settled_by_money_account_id", UUID.class),
                a.kind() == MoneyAccountKind.CASH_BOX ? rs.getLong("cash_balance_minor") : null);
    }

    static MoneyAccountView map(ResultSet rs, int row) throws SQLException {
        return new MoneyAccountView(
                rs.getObject("id", UUID.class),
                rs.getObject("entity_id", UUID.class),
                rs.getString("code"),
                MoneyAccountKind.valueOf(rs.getString("kind")),
                rs.getString("name"),
                rs.getObject("bank_party_id", UUID.class),
                rs.getString("bank_name"),
                rs.getString("currency").trim(),
                rs.getString("iban_last4"),
                rs.getString("account_ref"),
                rs.getObject("ledger_account_id", UUID.class),
                rs.getLong("opening_balance_minor"),
                Sql.date(rs, "opening_date"),
                MoneyAccountState.valueOf(rs.getString("state")),
                rs.getObject("last_statement_id", UUID.class),
                Sql.date(rs, "last_statement_end_date"),
                Sql.nullableLong(rs, "last_closing_balance_minor"),
                rs.getLong("statement_gap_minor"),
                rs.getInt("version"));
    }
}
