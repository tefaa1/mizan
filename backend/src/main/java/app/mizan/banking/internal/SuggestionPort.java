package app.mizan.banking.internal;

import app.mizan.banking.BankLineAiSuggestion;
import app.mizan.banking.matching.CandidateItem;
import app.mizan.banking.matching.CandidatePool;
import app.mizan.banking.matching.Tolerances;
import app.mizan.platform.calendar.CalendarRules;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.events.EventHub;
import app.mizan.banking.MatchingTopic;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * What {@code banking.ai} may do to banking data (r3.md 5): read the leftovers and the open provider remittances, write a
 * line's suggestion and hand a valid one to the proposal service. It posts nothing and approves nothing. The callers run
 * in a transaction with the tenant and the entity bound.
 */
@Component
public class SuggestionPort {

    /** A line (alias {@code l}) the deterministic pipeline could not settle (r3.md 5.1). */
    static final String IS_LEFTOVER = """
            (l.state = 'UNMATCHED' or (l.state = 'PROPOSED' and exists (
                select 1 from banking.match_group lg
                where lg.id = l.match_group_id and lg.ambiguous and lg.actor_kind = 'RULE' and lg.state = 'PROPOSED')))
            """;

    /** The open items a suggestion may use, even though the candidate pool is wider (r3.md 17, D12). */
    static final Set<String> ACCOUNTS = Set.of("REMITTANCE_IN_TRANSIT", "PROVIDER_PAYABLE");

    /** A leftover; the narration is the stored, canonical text. */
    public record Line(UUID id, String moneyAccount, LocalDate bookingDate, LocalDate valueDate, long amountMinor,
            String currency, String narration) {
    }

    /**
     * An open provider remittance.
     *
     * @param statementDate  the day the item opened, which is the statement's date
     * @param balanceMinor   ledger balance, signed
     * @param availableMinor balance minus the reservations of live groups
     */
    public record Item(String accountKey, String itemKey, UUID partyId, String providerCode, String nameEn,
            String nameAr, List<String> aliases, String statementRef, LocalDate periodStart, LocalDate periodEnd,
            LocalDate statementDate, long balanceMinor, long availableMinor) {

        public String identity() {
            return accountKey + "/" + itemKey;
        }
    }

    /** Every open provider remittance of an entity and currency, with the calendar and contract tolerances. */
    public record Universe(List<Item> items, CalendarRules calendar, Tolerances tolerances) {
    }

    /** A valid suggestion about to become a PROPOSED group. */
    public record Proposal(UUID entityId, UUID lineId, List<Item> items, String ruleVersion,
            Map<String, Object> evidence, UUID requestedBy) {
    }

    /** @param reason null, {@code line_changed} or {@code item_changed} (then nothing was written) */
    public record Proposed(UUID matchGroupId, String fromState, String reason) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final CandidateLoader loader;
    private final MatchingService matching;
    private final EventHub hub;
    private final AppClock clock;

    SuggestionPort(JdbcClient jdbc, JsonMapper json, CandidateLoader loader, MatchingService matching, EventHub hub,
            AppClock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.loader = loader;
        this.matching = matching;
        this.hub = hub;
        this.clock = clock;
    }

    public java.time.Instant now() {
        return clock.instant();
    }

    /** The lines of the entity among {@code ids}, whatever their state (404 checks). */
    public List<UUID> known(UUID entityId, Collection<UUID> ids) {
        return jdbc.sql("""
                        select l.id from banking.bank_line l where l.id = any(cast(:ids as uuid[])) and l.entity_id = :e
                        """)
                .param("ids", Sql.uuidArray(ids)).param("e", entityId).query(UUID.class).list();
    }

    /** The leftovers of the entity among {@code ids}. */
    public List<Line> leftovers(UUID entityId, Collection<UUID> ids) {
        return jdbc.sql("""
                        select l.id, m.code, l.booking_date, l.value_date, l.amount_minor, l.currency, l.narration
                        from banking.bank_line l join banking.money_account m on m.id = l.money_account_id
                        where l.id = any(cast(:ids as uuid[])) and l.entity_id = :e and
                        """ + IS_LEFTOVER + " order by l.value_date, l.id")
                .param("ids", Sql.uuidArray(ids)).param("e", entityId)
                .query((rs, n) -> new Line(rs.getObject("id", UUID.class), rs.getString("code"),
                        Sql.date(rs, "booking_date"), Sql.date(rs, "value_date"), rs.getLong("amount_minor"),
                        rs.getString("currency").trim(), rs.getString("narration") == null ? ""
                                : rs.getString("narration")))
                .list();
    }

    public Universe universe(UUID entityId, String currency) {
        CandidatePool pool = loader.pool(entityId, currency);
        List<CandidateItem> open = pool.openItems().stream()
                .filter(i -> ACCOUNTS.contains(i.accountKey()) && i.partyId() != null).toList();
        Map<UUID, String[]> names = new HashMap<>();
        jdbc.sql("select p.id, p.name_en, p.name_ar from party p where p.id = any(cast(:ids as uuid[]))")
                .param("ids", Sql.uuidArray(open.stream().map(CandidateItem::partyId).distinct().toList()))
                .query((rs, n) -> names.put(rs.getObject("id", UUID.class),
                        new String[] {rs.getString("name_en"), rs.getString("name_ar")}))
                .list();
        Map<String, Object[]> statements = new HashMap<>();
        jdbc.sql("""
                        select distinct on (s.statement_key) s.statement_key, s.statement_ref, s.period_start, s.period_end
                        from intake.v_statement s
                        where s.entity_id = :e and s.statement_key = any(cast(:keys as text[]))
                          and s.state <> 'SUPERSEDED'
                        order by s.statement_key, s.revision desc
                        """)
                .param("e", entityId)
                .param("keys", Sql.textArray(open.stream().map(i -> statementKey(i.itemKey())).distinct().toList()))
                .query((rs, n) -> statements.put(rs.getString("statement_key"), new Object[] {
                        rs.getString("statement_ref"), Sql.date(rs, "period_start"), Sql.date(rs, "period_end")}))
                .list();
        List<Item> items = new ArrayList<>();
        for (CandidateItem i : open) {
            String[] name = names.getOrDefault(i.partyId(), new String[] {null, null});
            Object[] s = statements.getOrDefault(statementKey(i.itemKey()), new Object[] {i.token(), null, null});
            items.add(new Item(i.accountKey(), i.itemKey(), i.partyId(), i.partyCode(), plainName(name[0]),
                    plainName(name[1]), List.of(), s[0] == null ? i.token() : (String) s[0], (LocalDate) s[1],
                    (LocalDate) s[2], i.openedOn(), i.balanceMinor(), i.availableMinor()));
        }
        return new Universe(List.copyOf(items), pool.calendar(), pool.tolerances());
    }

    /** {@code REMIT:NILE:NE-20261101} names the statement {@code NILE:NE-20261101}. */
    private static String statementKey(String itemKey) {
        return itemKey.substring(itemKey.indexOf(':') + 1);
    }

    /** Drops a parenthesized note such as "(fictional)" from a party name. */
    private static String plainName(String name) {
        return name == null ? "" : name.replaceAll("\\s*\\([^)]*\\)\\s*", " ").strip();
    }

    /** Locks the batch's lines in id order, before any proposal takes the allocation lock. */
    public void lock(UUID entityId, Collection<UUID> ids) {
        jdbc.sql("""
                        select l.id from banking.bank_line l
                        where l.id = any(cast(:ids as uuid[])) and l.entity_id = :e order by l.id for update
                        """)
                .param("ids", Sql.uuidArray(ids)).param("e", entityId).query(UUID.class).list();
    }

    /** Re-checks the line and its items under the allocation lock, then proposes; never throws for a stale input. */
    public Proposed propose(Proposal proposal) {
        return matching.proposeSuggestion(proposal);
    }

    public void write(UUID entityId, UUID lineId, BankLineAiSuggestion suggestion) {
        jdbc.sql("""
                        update banking.bank_line set ai_suggestion = cast(:s as jsonb), version = version + 1
                        where id = :id and entity_id = :e
                        """)
                .param("s", json.writeValueAsString(suggestion)).param("id", lineId).param("e", entityId).update();
    }

    /** Announces the finished run after commit. */
    public void changed(UUID correlationId, List<UUID> lineIds) {
        hub.publish(MatchingTopic.NAME, MatchingTopic.SUGGESTIONS_CHANGED,
                new MatchingTopic.SuggestionsChanged(correlationId, lineIds));
    }

    public Optional<BankLineAiSuggestion> suggestion(UUID lineId) {
        return Optional.ofNullable(suggestions(jdbc, json, List.of(lineId)).get(lineId));
    }

    static Map<UUID, BankLineAiSuggestion> suggestions(JdbcClient jdbc, JsonMapper json, Collection<UUID> ids) {
        Map<UUID, BankLineAiSuggestion> found = new HashMap<>();
        if (!ids.isEmpty()) {
            jdbc.sql("""
                            select l.id, l.ai_suggestion::text as s from banking.bank_line l
                            where l.id = any(cast(:ids as uuid[])) and l.ai_suggestion is not null
                            """)
                    .param("ids", Sql.uuidArray(ids))
                    .query((rs, n) -> found.put(rs.getObject("id", UUID.class),
                            json.readValue(rs.getString("s"), BankLineAiSuggestion.class)))
                    .list();
        }
        return found;
    }
}
