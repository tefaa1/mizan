package app.mizan.ledger;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * SPI between the ledger's posting worker and the posting rules (docs/spec/ledger.md 8.2, 9).
 *
 * <p>The ledger drains PENDING business events (job {@link LedgerJobs#POST_EVENTS}) and asks the composer what each one
 * posts; postingrules implements it (exactly one bean) with the entity's ruleset effective at the event's document
 * date. The ledger owns every write: it resolves accounts, converts currencies, routes the journal to its period,
 * inserts it with one set-based statement, maintains open items and marks the event. A composer only reads (its own
 * rulesets, and ledger views such as {@code ledger.v_open_item} for overflow caps) and never writes.
 *
 * <p>This keeps SPEC 4.1's rule (no module injects another business module's bean): the ledger injects its own
 * interface; postingrules depends on the ledger API, never the other way round.
 */
public interface JournalComposer {

    /** What {@code event} posts. Must be deterministic for the same event, ruleset version and ledger state. */
    Composition compose(EventToPost event);

    /**
     * A business event the worker is about to post.
     *
     * @param generation         the generation the journal will get (1, or n+1 on a repost)
     * @param functionalCurrency the entity's functional currency (amounts without a currency are in it)
     */
    record EventToPost(UUID id, UUID entityId, String functionalCurrency, String eventType, String eventKey,
            LocalDate documentDate, String sourceModule, String sourceType, UUID sourceId, JsonNode payload,
            int generation) {

        public EventToPost {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(entityId, "entityId");
            Objects.requireNonNull(functionalCurrency, "functionalCurrency");
            Objects.requireNonNull(eventType, "eventType");
            Objects.requireNonNull(eventKey, "eventKey");
            Objects.requireNonNull(documentDate, "documentDate");
            Objects.requireNonNull(payload, "payload");
        }
    }

    /** The composer's answer. */
    sealed interface Composition {
    }

    /** Post this journal (generation {@link EventToPost#generation()} of the event). */
    record Post(JournalDraft journal) implements Composition {

        public Post {
            Objects.requireNonNull(journal, "journal");
        }
    }

    /**
     * Reverse the live journal of another event (BankMatchReversed reverses {@code BankLineMatched:{matchGroupId}}).
     * The reversal journal belongs to this event (generation 1) and mirrors the target's lines negated.
     */
    record ReverseEvent(String targetEventKey, String description) implements Composition {

        public ReverseEvent {
            Objects.requireNonNull(targetEventKey, "targetEventKey");
            Objects.requireNonNull(description, "description");
        }
    }

    /** The ruleset posts nothing for this event (e.g. a zero-amount event); the event becomes POSTED without a journal. */
    record NothingToPost(String reason) implements Composition {
    }

    /**
     * The rules cannot post this event ({@code no_rule}, {@code missing_member}, {@code unknown_account},
     * {@code negative_amount}, ...); the event becomes FAILED with {@code code: message} as its last error.
     */
    record Rejected(String code, String message) implements Composition {

        public Rejected {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(message, "message");
        }
    }

    /**
     * A journal as the rules produce it.
     *
     * @param rulesetId      the posting.posting_ruleset row used
     * @param rulesetVersion its version number
     * @param ruleId         the rule inside the ruleset
     * @param description    journal description ({@code COD delivery AWB123})
     * @param lines          at least two lines, in output order (becomes {@code line_no})
     */
    record JournalDraft(UUID rulesetId, int rulesetVersion, String ruleId, String description, List<LineDraft> lines,
            JournalKind journalKind) {

        public JournalDraft {
            Objects.requireNonNull(rulesetId, "rulesetId");
            Objects.requireNonNull(ruleId, "ruleId");
            Objects.requireNonNull(description, "description");
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
            journalKind = journalKind == null ? JournalKind.RULE : journalKind;
            if (journalKind == JournalKind.REVERSAL) {
                throw new IllegalArgumentException("a rule journal is RULE or ADJUSTMENT");
            }
        }

        /** A RULE journal (R1 constructor). */
        public JournalDraft(UUID rulesetId, int rulesetVersion, String ruleId, String description,
                List<LineDraft> lines) {
            this(rulesetId, rulesetVersion, ruleId, description, lines, JournalKind.RULE);
        }
    }

    /**
     * One line of a journal draft.
     *
     * @param account              which account (system key, chart code or id)
     * @param currency             transaction currency; null = the functional currency
     * @param amountMinor          signed transaction amount, + = debit (0 only for FX line kinds)
     * @param functionalAmountMinor signed functional amount when the rules know it (FX kinds, document rates); null =
     *                             the ledger converts at the event's rate
     * @param openItemKey          required on control accounts
     * @param overflow             where the part of this line that would move its open item past zero goes (ADR-003:
     *                             the part that closes the item stays on the key, the excess, or all of it when the
     *                             item is missing or closed, goes to the overflow); null = crossing zero fails (MZ003)
     * @param itemOpenedOn         the open item's own date when this line opens it (go-live items); null = the journal
     *                             document date
     * @param partyId              counterparty, may be null
     * @param kind                 line kind
     * @param taxCode              tax code of VAT lines ({@code EG-VAT-14}), else null
     * @param memo                 optional line text
     * @param taxRole              BASE or TAX (R2b tax tag, needs taxCode and taxKey), else null
     * @param taxKey               the tax tag key ({@code BILL:{billId}}), else null
     * @param carrying             R2a realized FX: the functional amount is the carrying amount of the open item the
     *                             line settles (foreign currency, keyed line); the ledger adds the trading-account
     *                             legs and the REALIZED_FX line (r2a 2.9, D18)
     */
    record LineDraft(AccountRef account, String currency, long amountMinor, Long functionalAmountMinor,
            String openItemKey, Overflow overflow, LocalDate itemOpenedOn, UUID partyId, LineKind kind, String taxCode,
            String memo, String taxRole, String taxKey, boolean carrying) {

        public LineDraft {
            Objects.requireNonNull(account, "account");
            Objects.requireNonNull(kind, "kind");
            if (overflow != null && openItemKey == null) {
                throw new IllegalArgumentException("an overflow needs an open-item key on the line");
            }
            if ((taxRole == null) != (taxKey == null) || (taxRole != null && taxCode == null)) {
                throw new IllegalArgumentException("a tax tag needs taxCode, taxRole and taxKey together");
            }
            if (taxRole != null && !taxRole.equals("BASE") && !taxRole.equals("TAX")) {
                throw new IllegalArgumentException("taxRole is BASE or TAX, not " + taxRole);
            }
            if (carrying && (openItemKey == null || functionalAmountMinor != null)) {
                throw new IllegalArgumentException("a CARRYING line needs an open-item key and no functional amount");
            }
        }

        /** An untagged line (R1 constructor). */
        public LineDraft(AccountRef account, String currency, long amountMinor, Long functionalAmountMinor,
                String openItemKey, Overflow overflow, LocalDate itemOpenedOn, UUID partyId, LineKind kind,
                String taxCode, String memo) {
            this(account, currency, amountMinor, functionalAmountMinor, openItemKey, overflow, itemOpenedOn, partyId,
                    kind, taxCode, memo, null, null, false);
        }

        /** A functional-currency NORMAL line. */
        public static LineDraft of(AccountRef account, long amountMinor, String openItemKey) {
            return new LineDraft(account, null, amountMinor, null, openItemKey, null, null, null, LineKind.NORMAL, null,
                    null);
        }
    }

    /**
     * The overflow of a line (for example {@code Cr PROVIDER_PAYABLE [OVERPAY:{statementKey}]} for COD credited beyond
     * the shipment's open balance).
     *
     * @param account     the overflow account
     * @param openItemKey the overflow key (required when the account is a control account)
     */
    record Overflow(AccountRef account, String openItemKey) {

        public Overflow {
            Objects.requireNonNull(account, "account");
        }
    }

    /** How a line names its account. */
    sealed interface AccountRef {
    }

    /** By system key ({@link SystemAccounts}). */
    record BySystemKey(String systemKey) implements AccountRef {

        public BySystemKey {
            Objects.requireNonNull(systemKey, "systemKey");
        }
    }

    /** By chart code (the OPENING ruleset, whose lines come from the imported trial balance). */
    record ByCode(String code) implements AccountRef {

        public ByCode {
            Objects.requireNonNull(code, "code");
        }
    }

    /** By account id (the money account's ledger account of banking events). */
    record ById(UUID accountId) implements AccountRef {

        public ById {
            Objects.requireNonNull(accountId, "accountId");
        }
    }
}
