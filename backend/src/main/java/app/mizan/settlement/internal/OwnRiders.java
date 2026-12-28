package app.mizan.settlement.internal;

import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.money.BalanceGuards;
import app.mizan.platform.web.DomainException;
import app.mizan.settlement.RemittanceVerified;
import app.mizan.settlement.SettlementTarget;
import app.mizan.settlement.internal.Model.Statement;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Own riders (r2a 2.8, 5.1): a remittance manifest of an OWN_RIDERS provider settles into the contract's cash box
 * ({@code settleToMoneyAccountCode}): RemittanceVerified carries {@code settlementTarget} with the receipt voucher
 * {@code RCV-{entityCode}-{yyyy}-{seq:6}} and the cash box moves by the net through {@code platform BalanceGuards}, in
 * the same transaction.
 */
@Component
class OwnRiders {

    private final JdbcClient jdbc;
    private final LegalEntities entities;
    private final BalanceGuards balances;

    OwnRiders(JdbcClient jdbc, LegalEntities entities, BalanceGuards balances) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.balances = balances;
    }

    /** The event with its target for an OWN_RIDERS provider; unchanged otherwise. */
    RemittanceVerified target(Statement st, RemittanceVerified event) {
        String code = jdbc.sql("""
                        select t.settle_to_money_account_code from settlement.v_contract_terms t
                        where t.entity_id = :e and t.provider_party_id = :p and t.provider_kind = 'OWN_RIDERS'
                          and t.effective_from <= :d and (t.effective_to is null or t.effective_to >= :d)
                        order by t.version desc limit 1
                        """)
                .param("e", st.entityId()).param("p", st.counterpartyId()).param("d", st.statementDate())
                .query(String.class).optional().orElse(null);
        if (code == null) {
            return event;
        }
        Map<String, Object> box = jdbc.sql("""
                        select id, ledger_account_id from banking.v_money_account
                        where entity_id = :e and code = :code and kind = 'CASH_BOX'
                        """)
                .param("e", st.entityId()).param("code", code).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> DomainException.conflict("money_account_not_found", "The own-riders contract "
                        + "settles to cash box " + code + ", which this entity does not have."));
        String entityCode = entities.find(st.entityId()).orElseThrow().code();
        int year = st.statementDate().getYear();
        long seq = jdbc.sql("""
                        select count(*) from intake.v_statement s
                        where s.entity_id = :e and s.kind = 'REMITTANCE' and s.state <> 'SUPERSEDED'
                          and extract(year from s.statement_date) = :y
                          and s.counterparty_party_id in (select t.provider_party_id from settlement.v_contract_terms t
                                                          where t.entity_id = :e and t.provider_kind = 'OWN_RIDERS')
                          and (s.statement_date, s.statement_ref) <= (:d, :ref)
                        """)
                .param("e", st.entityId()).param("y", year).param("d", st.statementDate())
                .param("ref", st.statementRef())
                .query(Long.class).single();
        String receipt = "RCV-%s-%d-%06d".formatted(entityCode, year, Math.max(1, seq));
        if (event.netMinor() != 0) {
            balances.move(st.entityId(), "CASHBOX:" + code, event.netMinor(), event.currency(), receipt);
        }
        return event.withTarget(new SettlementTarget("MONEY_ACCOUNT", (UUID) box.get("id"),
                (UUID) box.get("ledger_account_id"), receipt));
    }
}
