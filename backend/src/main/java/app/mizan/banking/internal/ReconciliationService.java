package app.mizan.banking.internal;

import app.mizan.banking.BankLineState;
import app.mizan.banking.MoneyAccountView;
import app.mizan.banking.web.ReconciliationBankItemDto;
import app.mizan.banking.web.ReconciliationBookItemDto;
import app.mizan.banking.web.ReconciliationStatementDto;
import app.mizan.ledger.BusinessEventTypes;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The bank reconciliation statement of a money account (docs/spec/banking.md 12):
 * {@code unexplained = bank - bankNotInBook + bookNotInBank - book}; zero is the close check.
 */
@Service
public class ReconciliationService {

    /** A statement of the account (closing balance and period end). */
    record StatementBalance(UUID id, LocalDate periodEnd, long closingMinor) {
    }

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final MoneyAccountService accounts;
    private final StatementProcessor statements;

    ReconciliationService(JdbcClient jdbc, AppClock clock, MoneyAccountService accounts,
            StatementProcessor statements) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
        this.statements = statements;
    }

    @Transactional(readOnly = true)
    public ReconciliationStatementDto statement(UUID entityId, UUID moneyAccountId, LocalDate requestedAsOf) {
        MoneyAccountView account = accounts.find(moneyAccountId)
                .filter(a -> a.entityId().equals(entityId))
                .orElseThrow(() -> DomainException.notFound("money_account", moneyAccountId));
        LocalDate asOf = requestedAsOf != null ? requestedAsOf
                : account.lastStatementEndDate() != null ? account.lastStatementEndDate() : clock.today();
        if (asOf.isBefore(account.openingDate())) {
            throw new DomainException("as_of_before_opening", "The account opened on " + account.openingDate()
                    + "; choose a date on or after it.", org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY);
        }

        // bank balance
        Optional<StatementBalance> base = jdbc.sql("""
                        select s.id, s.period_end, s.closing_balance_minor
                        from intake.v_statement s
                        where s.id in (select distinct l.statement_id from banking.bank_line l
                                       where l.money_account_id = :a
                                       union select m.last_statement_id from banking.money_account m
                                       where m.id = :a and m.last_statement_id is not null)
                          and s.period_end <= :asOf
                        order by s.period_end desc, s.id
                        limit 1
                        """)
                .param("a", account.id()).param("asOf", asOf)
                .query((rs, n) -> new StatementBalance(rs.getObject("id", UUID.class), Sql.date(rs, "period_end"),
                        rs.getLong("closing_balance_minor")))
                .optional();
        long bank;
        if (base.isPresent()) {
            long later = jdbc.sql("""
                            select coalesce(sum(l.amount_minor), 0) from banking.bank_line l
                            where l.money_account_id = :a and l.booking_date <= :asOf
                              and l.statement_id not in (select s.id from intake.v_statement s
                                                         where s.id in (select distinct statement_id
                                                                        from banking.bank_line
                                                                        where money_account_id = :a)
                                                           and s.period_end <= :end)
                            """)
                    .param("a", account.id()).param("asOf", asOf).param("end", base.get().periodEnd())
                    .query(Long.class).single();
            bank = base.get().closingMinor() + later;
        } else {
            long opening = statements.goLiveBalance(account.entityId(), account.code())
                    .orElse(account.openingBalanceMinor());
            long lines = jdbc.sql("""
                            select coalesce(sum(amount_minor), 0) from banking.bank_line
                            where money_account_id = :a and booking_date <= :asOf
                            """)
                    .param("a", account.id()).param("asOf", asOf).query(Long.class).single();
            bank = opening + lines;
        }

        // book balance
        long book = jdbc.sql("""
                        select coalesce(sum(b.balance_minor), 0) from ledger.fn_account_balances(:e, :asOf) b
                        where b.account_id = :account
                        """)
                .param("e", account.entityId()).param("asOf", asOf).param("account", account.ledgerAccountId())
                .query(Long.class).single();

        // bank not in book: lines booked by asOf whose journal is not in the book at asOf
        List<ReconciliationBankItemDto> bankNotInBook = jdbc.sql("""
                        select l.id, l.booking_date, l.value_date, l.narration, l.reference, l.amount_minor, l.state,
                               case when l.state = 'MATCHED' then 'BankLineMatched:' || l.match_group_id
                                    when l.state = 'CATEGORIZED' then 'BankLineCategorized:' || l.id end as event_key
                        from banking.bank_line l
                        where l.money_account_id = :a and l.booking_date <= :asOf
                          and (l.state in ('UNMATCHED', 'PROPOSED')
                               or not exists (
                                   select 1 from ledger.v_business_event be
                                   join ledger.v_journal j on j.id = be.journal_id
                                   where be.event_key = case when l.state in ('MATCHED', 'RECONCILED')
                                                                  then 'BankLineMatched:' || l.match_group_id
                                                             else 'BankLineCategorized:' || l.id end
                                     and be.status = 'POSTED' and j.document_date <= :asOf))
                        order by l.booking_date, l.line_no, l.id
                        """)
                .param("a", account.id()).param("asOf", asOf)
                .query((rs, n) -> {
                    BankLineState state = BankLineState.valueOf(rs.getString("state"));
                    String reason = switch (state) {
                        case UNMATCHED -> "Not matched yet";
                        case PROPOSED -> "Match proposed, waiting for approval";
                        default -> "Journal not posted by the as-of date";
                    };
                    return new ReconciliationBankItemDto(rs.getObject("id", UUID.class), Sql.date(rs, "booking_date"),
                            Sql.date(rs, "value_date"), rs.getString("narration"), rs.getString("reference"),
                            rs.getLong("amount_minor"), state, reason);
                })
                .list();
        long bankNotInBookMinor = bankNotInBook.stream().mapToLong(ReconciliationBankItemDto::amountMinor).sum();

        // book not in bank: postings by asOf that are neither the go-live opening nor banking journals of lines booked
        List<ReconciliationBookItemDto> bookNotInBank = jdbc.sql("""
                        select p.id, p.journal_id, j.number, p.document_date, j.source_module, j.description,
                               p.functional_amount_minor
                        from ledger.v_posting p
                        join ledger.v_journal j on j.id = p.journal_id
                        left join ledger.v_business_event be on be.id = j.business_event_id
                        where p.entity_id = :e and p.account_id = :account and p.document_date <= :asOf
                          and be.event_type is distinct from :goLive
                          and not (j.source_module = 'banking' and (
                                (j.source_type = 'match_group' and exists (
                                     select 1 from banking.match_item mi
                                     join banking.bank_line bl on bl.id = mi.bank_line_id
                                     where mi.match_group_id = j.source_id and bl.booking_date <= :asOf))
                             or (j.source_type = 'bank_line' and exists (
                                     select 1 from banking.bank_line bl
                                     where bl.id = j.source_id and bl.booking_date <= :asOf))))
                        order by p.document_date, j.number nulls last, p.id
                        """)
                .param("e", account.entityId()).param("account", account.ledgerAccountId()).param("asOf", asOf)
                .param("goLive", BusinessEventTypes.GO_LIVE_APPROVED)
                .query((rs, n) -> new ReconciliationBookItemDto(rs.getObject("id", UUID.class),
                        rs.getObject("journal_id", UUID.class), rs.getString("number"), Sql.date(rs, "document_date"),
                        rs.getString("source_module"), rs.getString("description"),
                        rs.getLong("functional_amount_minor")))
                .list();
        long bookNotInBankMinor = bookNotInBank.stream().mapToLong(ReconciliationBookItemDto::amountMinor).sum();

        long unexplained = bank - bankNotInBookMinor + bookNotInBankMinor - book;
        LocalDate coveredThrough = account.lastStatementEndDate();
        boolean complete = coveredThrough != null && !coveredThrough.isBefore(asOf);
        return new ReconciliationStatementDto(account.id(), account.code(), account.currency(), asOf, coveredThrough,
                complete, bank, book, bankNotInBook, bankNotInBookMinor, bookNotInBank, bookNotInBankMinor,
                unexplained, unexplained == 0);
    }
}
