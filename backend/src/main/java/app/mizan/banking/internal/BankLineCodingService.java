package app.mizan.banking.internal;

import app.mizan.platform.money.BalanceGuards;
import app.mizan.banking.BankLineCategorized;
import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankLineState;
import app.mizan.banking.BankingEvents;
import app.mizan.banking.MoneyAccountView;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manual coding of an UNMATCHED bank line (r2a 6.6 K2): CODED to accounts, a card settlement or a cash withdrawal;
 * Books-mode entities only (409 {@code mode_not_books}). Submits {@code BankLineCategorized}, audited
 * {@code bankline.coded}.
 */
@Service
public class BankLineCodingService {

    /** One requested coding line. */
    public record Line(UUID accountId, long netMinor, long vatMinor, String taxCode, String vatTreatment,
            String costCenter) {
    }

    /** What was done. */
    public record Result(UUID bankLineId, BankLineCategory category, BankLineCategorized.Coding coding,
            UUID businessEventId) {
    }

    private static final Set<String> TREATMENTS = Set.of("RECOVERABLE", "PENDING_EVIDENCE", "NON_RECOVERABLE", "NONE");

    private final JdbcClient jdbc;
    private final MoneyAccountService accounts;
    private final LineCoding coding;
    private final BusinessEvents events;
    private final AuditLog audit;
    private final AppClock clock;
    private final LegalEntities entities;
    private final BalanceGuards balances;

    BankLineCodingService(JdbcClient jdbc, MoneyAccountService accounts, LineCoding coding, BusinessEvents events,
            AuditLog audit, AppClock clock, LegalEntities entities, BalanceGuards balances) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.coding = coding;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
        this.entities = entities;
        this.balances = balances;
    }

    @Transactional
    public Result code(UUID entityId, UUID bankLineId, BankLineCategory category, List<Line> lines,
            UUID counterMoneyAccountId, UUID partyId, String note, UUID actorUserId) {
        BankLineRow line = jdbc.sql("select " + BankLineRow.COLUMNS
                        + " from banking.bank_line l where l.id = :id and l.entity_id = :e for update")
                .param("id", bankLineId).param("e", entityId).query(BankLineRow::map).optional()
                .orElseThrow(() -> DomainException.notFound("bank_line", bankLineId));
        if (line.state() != BankLineState.UNMATCHED) {
            throw DomainException.conflict("bank_line_not_unmatched", "Only an UNMATCHED line can be coded; this one "
                    + "is " + line.state() + ".");
        }
        boolean books = entities.find(entityId).map(e -> e.mode() != EntityMode.FINANCE_OPS).orElse(false);
        if (!books) {
            throw DomainException.conflict("mode_not_books", "Coding bank lines needs an entity in Books mode.");
        }
        MoneyAccountView account = accounts.find(line.moneyAccountId()).orElseThrow();
        BankLineCategorized payload;
        switch (category) {
            case CODED -> {
                if (lines == null || lines.isEmpty()) {
                    throw unprocessable("coding_not_balanced", "A coding needs at least one line.");
                }
                long total = 0;
                List<BankLineCategorized.CodingLine> coded = new ArrayList<>();
                for (Line l : lines) {
                    if (l.accountId() == null || l.netMinor() < 0 || l.vatMinor() < 0) {
                        throw unprocessable("invalid_coding", "Each line names an account with non-negative amounts.");
                    }
                    String treatment = l.vatTreatment() != null ? l.vatTreatment()
                            : l.vatMinor() == 0 ? "NONE" : "RECOVERABLE";
                    if (!TREATMENTS.contains(treatment)) {
                        throw unprocessable("invalid_coding", "Unknown VAT treatment " + treatment + ".");
                    }
                    if (l.vatMinor() > 0 && ("NONE".equals(treatment) || l.taxCode() != null
                            && (l.taxCode().endsWith("EXEMPT") || l.taxCode().endsWith("OUT-OF-SCOPE")))) {
                        // no rule posts this VAT, so the journal would never balance
                        throw unprocessable("vat_not_allowed", "A line without VAT treatment carries no VAT.");
                    }
                    Object[] acc = coding.account(entityId, l.accountId());
                    coded.add(new BankLineCategorized.CodingLine((UUID) acc[0], (String) acc[1], l.netMinor(),
                            l.vatMinor(), l.taxCode(), treatment, l.costCenter()));
                    total = Math.addExact(total, l.netMinor() + l.vatMinor());
                }
                if (total != Math.abs(line.amountMinor())) {
                    throw new DomainException("coding_not_balanced", "The coding lines sum to " + total
                            + " but the bank line is " + Math.abs(line.amountMinor()) + ".",
                            HttpStatus.UNPROCESSABLE_ENTITY, Map.of("codedMinor", total,
                            "lineMinor", Math.abs(line.amountMinor())));
                }
                payload = new BankLineCategorized(line.id(), account.id(), account.ledgerAccountId(),
                        line.valueDate(), line.amountMinor(), account.currency(), category, line.reference(),
                        new BankLineCategorized.Coding(coded, partyId, note), null, null, null, null);
            }
            case CARD_SETTLEMENT -> {
                UUID[] card = coding.moneyAccount(entityId, require(counterMoneyAccountId), "CARD");
                payload = new BankLineCategorized(line.id(), account.id(), account.ledgerAccountId(),
                        line.valueDate(), line.amountMinor(), account.currency(), category, line.reference(), null,
                        card[0], card[1], null, null);
            }
            case CASH_WITHDRAWAL -> {
                UUID[] box = coding.moneyAccount(entityId, require(counterMoneyAccountId), "CASH_BOX");
                payload = new BankLineCategorized(line.id(), account.id(), account.ledgerAccountId(),
                        line.valueDate(), line.amountMinor(), account.currency(), category, line.reference(), null,
                        null, null, box[0], box[1]);
            }
            default -> throw unprocessable("invalid_coding", "category is CODED, CARD_SETTLEMENT or CASH_WITHDRAWAL.");
        }
        jdbc.sql("""
                        update banking.bank_line
                        set state = 'CATEGORIZED', category = :category, coding = cast(:coding as jsonb),
                            categorized_by = :actor, categorized_at = :now, version = version + 1
                        where id = :id and state = 'UNMATCHED'
                        """)
                .param("category", category.name())
                .param("coding", payload.coding() == null ? null : RuleCoding.JSON.writeValueAsString(payload.coding()))
                .param("actor", actorUserId)
                .param("now", Sql.ts(clock.instant()))
                .param("id", line.id())
                .update();
        UUID eventId = events.submit(new BusinessEventDraft(entityId, BankingEvents.BANK_LINE_CATEGORIZED,
                BankingEvents.bankLineCategorizedKey(line.id()), line.valueDate(), BankingEvents.SOURCE_MODULE,
                BankingEvents.SOURCE_BANK_LINE, line.id(), payload));
        if (payload.cashMoneyAccountId() != null) {
            String box = jdbc.sql("select code from banking.money_account where id = :id")
                    .param("id", payload.cashMoneyAccountId()).query(String.class).single();
            balances.move(entityId, CashBoxBalances.key(box), Math.abs(line.amountMinor()), account.currency(),
                    "BANKLINE:" + line.id());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("category", category.name());
        data.put("amountMinor", line.amountMinor());
        data.put("moneyAccountId", account.id().toString());
        audit.recordForEntity(entityId, actorUserId == null ? Actor.system() : Actor.human(actorUserId),
                "bankline.coded", "bank_line", line.id().toString(), "Coded line " + line.lineNo() + " as " + category,
                data);
        return new Result(line.id(), category, payload.coding(), eventId);
    }

    private static UUID require(UUID id) {
        if (id == null) {
            throw unprocessable("invalid_coding", "The counter money account is required.");
        }
        return id;
    }

    private static DomainException unprocessable(String code, String message) {
        return new DomainException(code, message, HttpStatus.UNPROCESSABLE_ENTITY);
    }
}
