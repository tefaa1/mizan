package app.mizan.reporting.internal;

import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.reporting.AgingBucket;
import app.mizan.reporting.AgingProviderRow;
import app.mizan.reporting.CashAtCourierAging;
import app.mizan.reporting.Cockpit;
import app.mizan.reporting.CockpitTile;
import app.mizan.reporting.ReconciliationReviewQueue;
import app.mizan.reporting.ReconciliationStatus;
import app.mizan.reporting.ReconciliationStatusRow;
import app.mizan.reporting.ReportingApi;
import app.mizan.reporting.StatementOfAccount;
import app.mizan.reporting.StatementOfAccountLine;
import app.mizan.reporting.WaterfallCheck;
import app.mizan.reporting.WaterfallReport;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The read side of reporting (docs/spec/reporting.md 3-5): cockpit, waterfall, aging, statement of account and
 * reconciliation status. Only {@code v_*} views and {@code fn_*} functions of other modules and platform tables;
 * business dates are bind parameters.
 */
@Service
public class ReportQueries implements ReportingApi {

    /** Horizon of the claims-expiring tile (PRODUCT 7, disputes 9.3). */
    static final int EXPIRING_WITHIN_BD = 5;

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final LegalEntities entities;

    ReportQueries(JdbcClient jdbc, AppClock clock, LegalEntities entities) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.entities = entities;
    }

    LegalEntity entity(UUID entityId) {
        return entities.find(entityId).orElseThrow(() -> DomainException.notFound("Legal entity", entityId));
    }

    // --- cockpit ------------------------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Cockpit cockpit(UUID entityId, LocalDate asOf) {
        LegalEntity entity = entity(entityId);
        LocalDate today = asOf != null ? asOf : clock.today();
        String ccy = entity.functionalCurrency();
        return jdbc.sql("""
                        select banks.amount   as banks_amount,
                               banks.cnt      as banks_count,
                               cac.amount     as cac_amount,
                               cac.cnt        as cac_count,
                               rit.amount     as rit_amount,
                               rit_items.cnt  as rit_count,
                               gap.amount     as gap_amount,
                               expiring.amount as exp_amount,
                               expiring.cnt   as exp_count,
                               appr.amount    as appr_amount,
                               appr.cnt       as appr_count,
                               rec.amount     as rec_amount,
                               rec.cnt        as rec_count
                        from legal_entity e
                        cross join lateral (
                            select coalesce(sum(b.balance_minor), 0)::bigint as amount,
                                   (select count(*) from banking.v_money_account m
                                    where m.entity_id = e.id)::bigint as cnt
                            from ledger.fn_account_balances(e.id, :today) b
                            where b.account_id in (select m.ledger_account_id from banking.v_money_account m
                                                   where m.entity_id = e.id)) banks
                        cross join lateral (
                            select coalesce(sum(o.balance_minor), 0)::bigint as amount, count(*)::bigint as cnt
                            from ledger.v_open_item o
                            where o.entity_id = e.id and o.account_system_key = 'CASH_AT_COURIER'
                              and o.balance_minor <> 0) cac
                        cross join lateral (
                            select coalesce(sum(b.balance_minor), 0)::bigint as amount
                            from ledger.fn_account_balances(e.id, :today) b
                            where b.account_system_key = 'REMITTANCE_IN_TRANSIT') rit
                        cross join lateral (
                            select count(*)::bigint as cnt
                            from ledger.v_open_item o
                            where o.entity_id = e.id and o.account_system_key = 'REMITTANCE_IN_TRANSIT'
                              and o.balance_minor <> 0) rit_items
                        cross join lateral (
                            select coalesce(sum(w.amount_minor), 0)::bigint as amount
                            from reporting.fn_waterfall(e.id, null, :today) w
                            where w.kind = 'BAND' and w.key = 'unexplained') gap
                        cross join lateral (
                            select coalesce(sum(x.claimable_minor - x.recovered_minor), 0)::bigint as amount,
                                   count(*)::bigint as cnt
                            from disputes.v_exception x
                            where x.entity_id = e.id
                              and x.state in ('OPEN', 'IN_CLAIM')
                              and x.deadline_date >= :today
                              and x.deadline_date <= platform_add_business_days(
                                      coalesce(x.calendar_id, e.calendar_id), :today, :horizon)) expiring
                        cross join lateral (
                            select coalesce(sum(a.amount_minor), 0)::bigint as amount, count(*)::bigint as cnt
                            from approval_request a
                            where a.entity_id = e.id and a.state = 'PENDING') appr
                        cross join lateral (
                            select coalesce(sum(r.amount_minor), 0)::bigint as amount, count(*)::bigint as cnt
                            from disputes.v_recovery_allocation r
                            where r.entity_id = e.id
                              and r.allocated_on >= :monthStart and r.allocated_on <= :today) rec
                        where e.id = :entity
                        """)
                .param("entity", entityId)
                .param("today", today)
                .param("monthStart", today.withDayOfMonth(1))
                .param("horizon", EXPIRING_WITHIN_BD)
                .query((rs, n) -> new Cockpit(entityId, today, ccy, List.of(
                        new CockpitTile(CockpitTile.CASH_AT_BANKS, "Cash at banks", rs.getLong("banks_amount"),
                                rs.getLong("banks_count"), ccy, "Book balance of the money accounts"),
                        new CockpitTile(CockpitTile.CASH_AT_COURIERS, "Cash at couriers", rs.getLong("cac_amount"),
                                rs.getLong("cac_count"), ccy, "COD delivered, not yet on a remittance"),
                        new CockpitTile(CockpitTile.IN_TRANSIT, "Remittances in transit", rs.getLong("rit_amount"),
                                rs.getLong("rit_count"), ccy, "Remitted by couriers, not yet in the bank"),
                        new CockpitTile(CockpitTile.UNEXPLAINED_COD_GAP, "Unexplained COD gap",
                                rs.getLong("gap_amount"), null, ccy,
                                "COD not yet explained by fees, bank receipts, recoveries or write-offs"),
                        new CockpitTile(CockpitTile.CLAIMS_EXPIRING, "Claims expiring", rs.getLong("exp_amount"),
                                rs.getLong("exp_count"), ccy, "Within " + EXPIRING_WITHIN_BD + " business days"),
                        new CockpitTile(CockpitTile.PENDING_APPROVALS, "Pending approvals", rs.getLong("appr_amount"),
                                rs.getLong("appr_count"), ccy, "Waiting for a decision"),
                        new CockpitTile(CockpitTile.RECOVERED_THIS_MONTH, "Recovered this month",
                                rs.getLong("rec_amount"), rs.getLong("rec_count"), ccy,
                                "Allocated from courier recoveries since the 1st"))))
                .optional()
                .orElseThrow(() -> DomainException.notFound("Legal entity", entityId));
    }

    // --- waterfall ----------------------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public WaterfallReport waterfall(UUID entityId, LocalDate from, LocalDate to) {
        LegalEntity entity = entity(entityId);
        return waterfall(entity, null, from, to != null ? to : clock.today());
    }

    /** The waterfall of a fiscal period of the entity (404 period_not_found). */
    @Transactional(readOnly = true)
    public WaterfallReport periodWaterfall(UUID entityId, String periodCode) {
        LegalEntity entity = entity(entityId);
        Period period = period(entityId, periodCode);
        return waterfall(entity, period.code(), period.start(), period.end());
    }

    private WaterfallReport waterfall(LegalEntity entity, String periodCode, LocalDate from, LocalDate to) {
        List<WaterfallAssembler.Row> rows = jdbc.sql("""
                        select w.sort, w.key, w.kind, w.amount_minor
                        from reporting.fn_waterfall(:entity, cast(:from as date), cast(:to as date)) w
                        order by w.sort
                        """)
                .param("entity", entity.id())
                .param("from", from)
                .param("to", to)
                .query((rs, n) -> new WaterfallAssembler.Row(rs.getInt("sort"), rs.getString("key"),
                        rs.getString("kind"), rs.getLong("amount_minor")))
                .list();
        return WaterfallAssembler.assemble(periodCode, from, to, entity.functionalCurrency(), rows);
    }

    /** A fiscal period of the entity by code. */
    record Period(UUID id, String code, LocalDate start, LocalDate end) {
    }

    Period period(UUID entityId, String code) {
        return jdbc.sql("""
                        select fp.id, fp.code, fp.start_date, fp.end_date
                        from ledger.v_fiscal_period fp
                        where fp.entity_id = :entity and fp.code = :code
                        """)
                .param("entity", entityId)
                .param("code", code)
                .query((rs, n) -> new Period(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class)))
                .optional()
                .orElseThrow(() -> new DomainException("period_not_found",
                        "The entity has no fiscal period " + code + ".", HttpStatus.NOT_FOUND,
                        Map.of("period", code)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<WaterfallCheck> waterfallChecks(UUID entityId) {
        return jdbc.sql("""
                        select c.check_id, c.difference_minor
                        from reporting.v_waterfall_check c
                        where c.entity_id = :entity
                        order by c.check_id
                        """)
                .param("entity", entityId)
                .query((rs, n) -> new WaterfallCheck(rs.getString("check_id"), rs.getLong("difference_minor")))
                .list();
    }

    // --- cash-at-courier aging ----------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public CashAtCourierAging cashAtCourierAging(UUID entityId, LocalDate asOf) {
        return cashAtCourierAging(entityId, asOf, null);
    }

    @Transactional(readOnly = true)
    public CashAtCourierAging cashAtCourierAging(UUID entityId, LocalDate asOf, UUID providerPartyId) {
        LegalEntity entity = entity(entityId);
        LocalDate today = asOf != null ? asOf : clock.today();
        List<AgingCell> cells = agingCells(entity, today, providerPartyId);
        long[] amounts = new long[AgingBuckets.COUNT];
        long[] counts = new long[AgingBuckets.COUNT];
        Map<UUID, ProviderAcc> providers = new LinkedHashMap<>();
        for (AgingCell cell : cells) {
            amounts[cell.bucket()] += cell.amount();
            counts[cell.bucket()] += cell.count();
            ProviderAcc acc = providers.computeIfAbsent(cell.partyId(),
                    id -> new ProviderAcc(id, cell.partyCode(), cell.partyName()));
            acc.amounts[cell.bucket()] += cell.amount();
            acc.counts[cell.bucket()] += cell.count();
        }
        List<AgingProviderRow> rows = providers.values().stream()
                .map(p -> new AgingProviderRow(p.id, p.code, p.name, sum(p.amounts), sum(p.counts),
                        AgingBuckets.of(p.amounts, p.counts)))
                .toList();
        return new CashAtCourierAging(today, entity.functionalCurrency(), sum(amounts), sum(counts),
                AgingBuckets.of(amounts, counts), rows);
    }

    record AgingCell(UUID partyId, String partyCode, String partyName, int bucket, long amount, long count) {
    }

    private static final class ProviderAcc {
        final UUID id;
        final String code;
        final String name;
        final long[] amounts = new long[AgingBuckets.COUNT];
        final long[] counts = new long[AgingBuckets.COUNT];

        ProviderAcc(UUID id, String code, String name) {
            this.id = id;
            this.code = code;
            this.name = name;
        }
    }

    private List<AgingCell> agingCells(LegalEntity entity, LocalDate today, UUID partyId) {
        return jdbc.sql("""
                        select o.party_id, pt.code as party_code, pt.name_en as party_name,
                               reporting.fn_age_bucket(platform_business_days_between(:calendar, o.opened_on, :today))
                                   as bucket,
                               sum(o.balance_minor)::bigint as amount, count(*)::bigint as cnt
                        from ledger.v_open_item o
                        left join party pt on pt.id = o.party_id
                        where o.entity_id = :entity
                          and o.account_system_key = 'CASH_AT_COURIER'
                          and o.balance_minor <> 0
                          and (cast(:party as uuid) is null or o.party_id = cast(:party as uuid))
                        group by o.party_id, pt.code, pt.name_en, 4
                        order by pt.code nulls last, 4
                        """)
                .param("entity", entity.id())
                .param("calendar", entity.calendarId())
                .param("today", today)
                .param("party", partyId)
                .query((rs, n) -> new AgingCell(rs.getObject("party_id", UUID.class), rs.getString("party_code"),
                        rs.getString("party_name"), Math.min(Math.max(rs.getInt("bucket"), 0), 3),
                        rs.getLong("amount"), rs.getLong("cnt")))
                .list();
    }

    private static long sum(long[] values) {
        long total = 0;
        for (long v : values) {
            total += v;
        }
        return total;
    }

    // --- statement of account -----------------------------------------------------------------------------------------

    record PartyInfo(UUID id, String code, String nameEn, String nameAr) {
    }

    record SoaRow(java.sql.Date date, UUID journalId, String number, String description, String eventType,
            boolean reversal, String refKey, int keyCount, String singleKey, long debit, long credit, long balance) {
    }

    @Transactional(readOnly = true)
    public StatementOfAccount statementOfAccount(UUID entityId, UUID partyId, LocalDate from, LocalDate to) {
        LegalEntity entity = entity(entityId);
        LocalDate today = clock.today();
        LocalDate end = to != null ? to : today;
        LocalDate start = from != null ? from : end.withDayOfMonth(1);
        if (start.isAfter(end)) {
            throw new DomainException("invalid_range", "from must be on or before to.", HttpStatus.BAD_REQUEST,
                    Map.of("from", start.toString(), "to", end.toString()));
        }
        PartyInfo party = jdbc.sql("select id, code, name_en, name_ar from party where id = :id")
                .param("id", partyId)
                .query((rs, n) -> new PartyInfo(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("name_en"), rs.getString("name_ar")))
                .optional()
                .orElseThrow(() -> new DomainException("party_not_found", "There is no party " + partyId + ".",
                        HttpStatus.NOT_FOUND, Map.of("partyId", partyId.toString())));

        String partyPostings = """
                with s_acc as (select a.id from ledger.v_account a
                               where a.entity_id = :entity
                                 and a.system_key in ('CASH_AT_COURIER', 'REMITTANCE_IN_TRANSIT', 'PROVIDER_PAYABLE')),
                     party_keys as (select o.item_key from ledger.v_open_item o
                                    where o.entity_id = :entity and o.party_id = :party
                                      and o.account_id in (select id from s_acc)),
                     pp as (select p.journal_id, p.document_date, p.functional_amount_minor as amt, p.open_item_key
                            from ledger.v_posting p
                            where p.entity_id = :entity
                              and p.account_id in (select id from s_acc)
                              and (p.party_id = :party or p.open_item_key in (select item_key from party_keys)))
                """;
        long opening = jdbc.sql(partyPostings + """
                        select coalesce(sum(pp.amt), 0)::bigint from pp where pp.document_date < :from
                        """)
                .param("entity", entityId)
                .param("party", partyId)
                .param("from", start)
                .query(Long.class)
                .single();

        List<SoaRow> rows = jdbc.sql(partyPostings + """
                        , per_journal as (
                            select pp.journal_id,
                                   min(pp.document_date) as document_date,
                                   sum(greatest(pp.amt, 0))::bigint as debit,
                                   sum(greatest(-pp.amt, 0))::bigint as credit,
                                   min(pp.open_item_key) filter (where split_part(pp.open_item_key, ':', 1)
                                       in ('REMIT', 'PROVIDER_AP', 'OVERPAY')) as ref_key,
                                   count(distinct pp.open_item_key)::int as key_count,
                                   min(pp.open_item_key) as single_key
                            from pp
                            where pp.document_date >= :from and pp.document_date <= :to
                            group by pp.journal_id)
                        select pj.document_date, pj.journal_id, j.number, j.description,
                               coalesce(oe.event_type, e.event_type) as event_type,
                               j.reverses_journal_id is not null as reversal,
                               pj.ref_key, pj.key_count, pj.single_key, pj.debit, pj.credit,
                               (:opening + sum(pj.debit - pj.credit)
                                   over (order by pj.document_date, j.created_at, pj.journal_id))::bigint as balance
                        from per_journal pj
                        join ledger.v_journal j on j.id = pj.journal_id
                        left join ledger.v_business_event e on e.id = j.business_event_id
                        left join ledger.v_journal o on o.id = j.reverses_journal_id
                        left join ledger.v_business_event oe on oe.id = o.business_event_id
                        order by pj.document_date, j.created_at, pj.journal_id
                        """)
                .param("entity", entityId)
                .param("party", partyId)
                .param("from", start)
                .param("to", end)
                .param("opening", opening)
                .query((rs, n) -> new SoaRow(rs.getDate("document_date"), rs.getObject("journal_id", UUID.class),
                        rs.getString("number"), rs.getString("description"), rs.getString("event_type"),
                        rs.getBoolean("reversal"), rs.getString("ref_key"), rs.getInt("key_count"),
                        rs.getString("single_key"), rs.getLong("debit"), rs.getLong("credit"),
                        rs.getLong("balance")))
                .list();

        List<StatementOfAccountLine> lines = new ArrayList<>(rows.size());
        long debit = 0;
        long credit = 0;
        for (SoaRow row : rows) {
            DocumentTypes type = DocumentTypes.of(row.eventType(), row.reversal(), row.debit() - row.credit());
            String key = row.refKey() != null ? row.refKey() : row.keyCount() == 1 ? row.singleKey() : null;
            String ref = key == null ? null : key.substring(key.indexOf(':') + 1);
            lines.add(new StatementOfAccountLine(row.date().toLocalDate(), type.name(), type.labelEn(),
                    type.labelAr(), ref, row.description(), row.journalId(), row.number(), key, row.debit(),
                    row.credit(), row.balance()));
            debit += row.debit();
            credit += row.credit();
        }
        List<AgingBucket> aging = cashAtCourierAging(entityId, today, partyId).buckets();
        return new StatementOfAccount(party.id(), party.code(), party.nameEn(), party.nameAr(),
                "Statement of account", "كشف حساب", start, end, today, entity.functionalCurrency(), opening,
                opening + debit - credit, debit, credit, lines, aging);
    }

    // --- reconciliation status ----------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public ReconciliationStatus reconciliationStatus(UUID entityId, UUID moneyAccountId) {
        LegalEntity entity = entity(entityId);
        LocalDate today = clock.today();
        if (moneyAccountId != null) {
            boolean exists = jdbc.sql("""
                            select count(*) from banking.v_money_account m where m.id = :id and m.entity_id = :entity
                            """)
                    .param("id", moneyAccountId)
                    .param("entity", entityId)
                    .query(Long.class)
                    .single() > 0;
            if (!exists) {
                throw new DomainException("money_account_not_found", "There is no money account " + moneyAccountId
                        + ".", HttpStatus.NOT_FOUND, Map.of("moneyAccountId", moneyAccountId.toString()));
            }
        }
        String lines = """
                with l as (
                    select m.code as source, m.name as source_name, l.amount_minor, l.state, l.value_date,
                           case when l.state = 'CATEGORIZED' then 'BANK_RULE'
                                when g.id is null then 'UNMATCHED'
                                else g.strategy end as strategy,
                           (l.state in ('MATCHED', 'RECONCILED') and g.actor_kind = 'RULE')
                               or (l.state = 'CATEGORIZED' and l.bank_rule_id is not null) as auto_matched,
                           l.state in ('MATCHED', 'RECONCILED', 'CATEGORIZED') as matched
                    from banking.v_bank_line l
                    join banking.v_money_account m on m.id = l.money_account_id
                    left join banking.v_match_group g on g.id = l.match_group_id
                    where l.entity_id = :entity
                      and (cast(:account as uuid) is null or l.money_account_id = cast(:account as uuid)))
                """;
        List<ReconciliationStatusRow> rows = jdbc.sql(lines + """
                        select case when grouping(source) = 1 then null else source end as source,
                               case when grouping(source) = 1 then null else max(source_name) end as source_name,
                               case when grouping(strategy) = 1 then null else strategy end as strategy,
                               count(*) filter (where matched)::bigint as matched_count,
                               count(*) filter (where auto_matched)::bigint as auto_count,
                               count(*)::bigint as line_count,
                               coalesce(sum(amount_minor) filter (where matched), 0)::bigint as matched_minor
                        from l
                        group by grouping sets ((source, strategy), (source), ())
                        order by grouping(source), source, grouping(strategy), strategy
                        """)
                .param("entity", entityId)
                .param("account", moneyAccountId)
                .query((rs, n) -> new ReconciliationStatusRow(rs.getString("source"), rs.getString("source_name"),
                        rs.getString("strategy"), rs.getLong("matched_count"), rs.getLong("auto_count"),
                        rs.getLong("line_count"), rs.getLong("matched_minor"), entity.functionalCurrency()))
                .list();

        long[] amounts = new long[AgingBuckets.COUNT];
        long[] counts = new long[AgingBuckets.COUNT];
        jdbc.sql(lines + """
                        select reporting.fn_age_bucket(platform_business_days_between(:calendar, l.value_date, :today))
                                   as bucket,
                               sum(l.amount_minor)::bigint as amount, count(*)::bigint as cnt
                        from l
                        where l.state = 'UNMATCHED'
                        group by 1
                        """)
                .param("entity", entityId)
                .param("account", moneyAccountId)
                .param("calendar", entity.calendarId())
                .param("today", today)
                .query((rs, n) -> {
                    int bucket = Math.min(Math.max(rs.getInt("bucket"), 0), 3);
                    amounts[bucket] += rs.getLong("amount");
                    counts[bucket] += rs.getLong("cnt");
                    return bucket;
                })
                .list();

        ReconciliationReviewQueue queue = jdbc.sql("""
                        select count(*) filter (where not g.ambiguous)::bigint as waiting,
                               count(*) filter (where g.ambiguous)::bigint as ambiguous,
                               min(g.proposed_at) as oldest
                        from banking.v_match_group g
                        where g.entity_id = :entity and g.state = 'PROPOSED'
                          and (cast(:account as uuid) is null or g.money_account_id = cast(:account as uuid))
                        """)
                .param("entity", entityId)
                .param("account", moneyAccountId)
                .query((rs, n) -> {
                    java.sql.Timestamp oldest = rs.getTimestamp("oldest");
                    return new ReconciliationReviewQueue(rs.getLong("waiting"), rs.getLong("ambiguous"),
                            oldest == null ? null : oldest.toInstant().atZone(entity.zoneId()).toLocalDate());
                })
                .single();
        return new ReconciliationStatus(today, entity.functionalCurrency(), rows, AgingBuckets.of(amounts, counts),
                queue);
    }
}
