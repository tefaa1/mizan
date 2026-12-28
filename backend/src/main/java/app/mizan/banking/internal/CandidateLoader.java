package app.mizan.banking.internal;

import app.mizan.banking.matching.CandidateItem;
import app.mizan.banking.matching.CandidatePool;
import app.mizan.banking.matching.PartyTerms;
import app.mizan.banking.matching.Tolerances;
import app.mizan.ledger.SystemAccounts;
import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.calendar.CalendarRules;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Loads the candidate pool of an entity and currency (docs/spec/banking.md 7.1): open items of the R1 candidate accounts
 * with what live match groups have not reserved, the contract terms of their parties and the parties' names. The
 * caller holds the allocation lock.
 */
@Component
class CandidateLoader {

    /** Ledger accounts whose open items a bank line may clear in R1. */
    static final List<String> CANDIDATE_ACCOUNTS = List.of(SystemAccounts.REMITTANCE_IN_TRANSIT,
            SystemAccounts.PROVIDER_PAYABLE, "PAYOUT_IN_TRANSIT", "PAYMENTS_IN_TRANSIT", "PAYROLL_PAYABLE",
            "SOCIAL_INSURANCE_PAYABLE", "SALARY_TAX_PAYABLE", "ACCOUNTS_PAYABLE", "EMPLOYEE_PAYABLES",
            "EMPLOYEE_ADVANCES");

    /** Open-item prefixes whose clearing payables must hear about (r2a 5.1 payables.payments-matched). */
    static final List<String> PAYABLES_PREFIXES = List.of("PAY:", "BILL:", "EMP:", "ADV:", "SUPADV:", "PAYROLL:",
            "SI:", "SALTAX:");

    /** Reservations of live groups (PROPOSED not ambiguous, APPROVED until their journal posts). */
    static final String RESERVED = """
            reserved as (
                select mi.account_key, mi.open_item_key, sum(mi.amount_minor) as reserved_minor
                from banking.match_item mi
                join banking.match_group mg on mg.id = mi.match_group_id
                where mi.side = 'OPEN_ITEM' and mg.entity_id = :entity and mg.currency = :currency
                  and (cast(:excludeGroup as uuid) is null or mg.id <> :excludeGroup)
                  and ((mg.state = 'PROPOSED' and not mg.ambiguous)
                       or (mg.state = 'APPROVED' and not exists (
                               select 1 from ledger.v_business_event be
                               where be.event_key = 'BankLineMatched:' || mg.id and be.status = 'POSTED')))
                group by mi.account_key, mi.open_item_key)
            """;

    /** One open item with its availability, before the window is applied. */
    record OpenItem(UUID id, String accountKey, String accountCode, String itemKey, UUID partyId, String partyCode,
            LocalDate openedOn, long balanceMinor, long availableMinor, String currency, boolean open) {

        boolean candidateAccount() {
            return CANDIDATE_ACCOUNTS.contains(accountKey);
        }
    }

    private final JdbcClient jdbc;
    private final BusinessCalendar calendars;

    CandidateLoader(JdbcClient jdbc, BusinessCalendar calendars) {
        this.jdbc = jdbc;
        this.calendars = calendars;
    }

    /** The pool of every candidate item with money left. */
    CandidatePool pool(UUID entityId, String currency) {
        List<OpenItem> items = jdbc.sql("with " + RESERVED + """
                        select oi.id, oi.account_system_key, oi.account_code, oi.item_key, oi.party_id, p.code as party_code,
                               oi.opened_on, oi.balance_minor, oi.currency, oi.closed_on is null as open,
                               oi.balance_minor - coalesce(r.reserved_minor, 0) as available_minor
                        from ledger.v_open_item oi
                        left join reserved r on r.account_key = oi.account_system_key and r.open_item_key = oi.item_key
                        left join party p on p.id = oi.party_id
                        where oi.entity_id = :entity and oi.currency = :currency and oi.closed_on is null
                          and oi.account_system_key = any(cast(:accounts as text[]))
                          and oi.balance_minor - coalesce(r.reserved_minor, 0) <> 0
                        order by oi.opened_on, oi.item_key, oi.account_system_key
                        """)
                .param("entity", entityId)
                .param("currency", currency)
                .param("excludeGroup", null)
                .param("accounts", Sql.textArray(CANDIDATE_ACCOUNTS))
                .query((rs, n) -> openItem(rs))
                .list();
        return pool(entityId, items);
    }

    CandidatePool pool(UUID entityId, Collection<OpenItem> items) {
        CalendarRules calendar = calendars.forEntity(entityId);
        Tolerances tolerances = tolerances(entityId);
        List<CandidateItem> candidates = new ArrayList<>();
        Set<UUID> parties = new LinkedHashSet<>();
        for (OpenItem item : items) {
            int windowDays = tolerances.windowDays(item.partyId(), item.openedOn());
            candidates.add(new CandidateItem(item.id(), item.accountKey(), item.accountCode(), item.itemKey(),
                    item.partyId(), item.partyCode(), item.openedOn(), item.balanceMinor(), item.availableMinor(),
                    calendar.addBusinessDays(item.openedOn(), -Tolerances.EARLY_BD),
                    calendar.addBusinessDays(item.openedOn(), windowDays)));
            if (item.partyId() != null) {
                parties.add(item.partyId());
            }
        }
        return CandidatePool.of(candidates, calendar, tolerances, partyNames(parties));
    }

    /**
     * Availability of named items (manual proposals, approvals): every item of the entity with those keys, open or
     * not, in any currency, without the reservations of {@code excludeGroupId}.
     */
    Map<String, OpenItem> items(UUID entityId, String currency, Collection<String> identities, UUID excludeGroupId) {
        Map<String, OpenItem> found = new LinkedHashMap<>();
        if (identities.isEmpty()) {
            return found;
        }
        List<String> keys = identities.stream().map(i -> i.substring(i.indexOf('/') + 1)).distinct().toList();
        jdbc.sql("with " + RESERVED + """
                        select oi.id, oi.account_system_key, oi.account_code, oi.item_key, oi.party_id, p.code as party_code,
                               oi.opened_on, oi.balance_minor, oi.currency, oi.closed_on is null as open,
                               oi.balance_minor - coalesce(r.reserved_minor, 0) as available_minor
                        from ledger.v_open_item oi
                        left join reserved r on r.account_key = oi.account_system_key and r.open_item_key = oi.item_key
                        left join party p on p.id = oi.party_id
                        where oi.entity_id = :entity and oi.item_key = any(cast(:keys as text[]))
                        order by oi.closed_on nulls first, oi.opened_on desc
                        """)
                .param("entity", entityId)
                .param("currency", currency)
                .param("excludeGroup", excludeGroupId)
                .param("keys", Sql.textArray(keys))
                .query((rs, n) -> openItem(rs))
                .list()
                .forEach(item -> found.putIfAbsent(item.accountKey() + "/" + item.itemKey(), item));
        return found;
    }

    /** The contract terms of the entity's providers (settlement.v_contract_terms), every version. */
    Tolerances tolerances(UUID entityId) {
        List<PartyTerms> terms = jdbc.sql("""
                        select t.provider_party_id, t.contract_id, t.version, t.effective_from, t.effective_to,
                               coalesce(t.tolerance_minor, 0) as tolerance_minor, coalesce(t.tolerance_bp, 0) as tolerance_bp,
                               coalesce(t.expected_lag_bd, 0) as expected_lag_bd, coalesce(t.grace_bd, 0) as grace_bd
                        from settlement.v_contract_terms t
                        where t.entity_id = :entity
                        order by t.provider_party_id, t.version
                        """)
                .param("entity", entityId)
                .query((rs, n) -> new PartyTerms(rs.getObject("provider_party_id", UUID.class),
                        rs.getObject("contract_id", UUID.class), rs.getInt("version"),
                        Sql.date(rs, "effective_from"), Sql.date(rs, "effective_to"),
                        Math.max(0, rs.getLong("tolerance_minor")), Math.max(0, rs.getInt("tolerance_bp")),
                        Math.max(0, rs.getInt("expected_lag_bd")), Math.max(0, rs.getInt("grace_bd"))))
                .list();
        return Tolerances.of(terms);
    }

    /** Names of the parties (code, English, Arabic), for narration hints. */
    Map<UUID, List<String>> partyNames(Collection<UUID> parties) {
        Map<UUID, List<String>> names = new LinkedHashMap<>();
        if (parties.isEmpty()) {
            return names;
        }
        Map<UUID, List<String>> loaded = new HashMap<>();
        jdbc.sql("""
                        select p.id, p.code, p.name_en, p.name_ar from party p
                        where p.id = any(cast(:ids as uuid[])) order by p.code, p.id
                        """)
                .param("ids", Sql.uuidArray(parties))
                .query((rs, n) -> {
                    List<String> list = new ArrayList<>();
                    for (String column : List.of("name_ar", "name_en", "code")) {
                        String value = rs.getString(column);
                        if (value != null) {
                            list.add(value);
                        }
                    }
                    loaded.put(rs.getObject("id", UUID.class), list);
                    return null;
                })
                .list();
        for (UUID party : parties) {
            names.put(party, loaded.getOrDefault(party, List.of()));
        }
        return names;
    }

    private static OpenItem openItem(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new OpenItem(rs.getObject("id", UUID.class), rs.getString("account_system_key"),
                rs.getString("account_code"), rs.getString("item_key"), rs.getObject("party_id", UUID.class),
                rs.getString("party_code"), Sql.date(rs, "opened_on"), rs.getLong("balance_minor"),
                rs.getLong("available_minor"), rs.getString("currency"), rs.getBoolean("open"));
    }
}
