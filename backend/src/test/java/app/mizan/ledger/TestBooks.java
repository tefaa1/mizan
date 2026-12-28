package app.mizan.ledger;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.owner;

import app.mizan.platform.ids.Ids;
import app.mizan.postingrules.PostingRulesets;
import app.mizan.tax.TaxSetup;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A tenant with an EG entity whose books are installed the way the seed builder does it (docs/spec/ledger.md "Seed
 * hooks"): cut-over 2026-11-01, OPENING period October 2026, the EG chart, the EG tax codes and the EG-SYSTEM and
 * OPENING rulesets; plus the provider party SWIFT. Business date 2026-12-02 ({@code TestTenants.AS_OF_DATE}).
 */
public record TestBooks(UUID tenant, UUID entity, UUID swift, TransactionTemplate transactions) {

    public static final LocalDate CUT_OVER = LocalDate.of(2026, 11, 1);
    public static final LocalDate OPENING_END = LocalDate.of(2026, 10, 31);

    public static TestBooks install(ApplicationContext context) {
        return install(context, createTenant("REAL"), "EG01");
    }

    public static TestBooks install(ApplicationContext context, UUID tenant, String entityCode) {
        TransactionTemplate tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        UUID entity = createEntity(tenant, entityCode);
        owner().sql("update legal_entity set cut_over_date = :cut, opening_period_end = :end where id = :id")
                .param("cut", CUT_OVER).param("end", OPENING_END).param("id", entity).update();
        UUID swift = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar)
                        values (:id, :tenant, 'PROVIDER', 'SWIFT', 'Swift Couriers', 'سويفت')
                        on conflict (tenant_id, code) do nothing
                        """)
                .param("id", swift).param("tenant", tenant).update();
        swift = owner().sql("select id from party where tenant_id = :tenant and code = 'SWIFT'")
                .param("tenant", tenant).query(UUID.class).single();
        asSystem(tx, tenant, status -> {
            context.getBean(LedgerSetup.class).installEntity(entity);
            context.getBean(TaxSetup.class).installCountryPack("EG");
            context.getBean(PostingRulesets.class).installSystemRulesets(entity);
            return null;
        });
        return new TestBooks(tenant, entity, swift, tx);
    }

    public EgEventPayloads payloads() {
        return new EgEventPayloads(swift);
    }

    /** The id of the entity's account with this code. */
    public UUID account(String code) {
        return owner().sql("select id from ledger.account where entity_id = :e and code = :c")
                .param("e", entity).param("c", code).query(UUID.class).single();
    }

    /** Balance of an open item (null when absent). */
    public Long item(String key) {
        return owner().sql("select balance_minor from ledger.open_item where entity_id = :e and item_key = :k")
                .param("e", entity).param("k", key).query(Long.class).optional().orElse(null);
    }

    /** Violations per invariant check of the tenant (null = source not installed). */
    public java.util.Map<String, Long> invariants() {
        java.util.Map<String, Long> out = new java.util.TreeMap<>();
        owner().sql("select check_id, violations from ledger.fn_invariant_report() where tenant_id = :t")
                .param("t", tenant)
                .query(rs -> {
                    out.put(rs.getString("check_id"), (Long) rs.getObject("violations"));
                });
        return out;
    }

    /**
     * The invariant checks the ledger's own rows decide: all but {@code cash_at_courier_keys_known} (needs commerce's
     * shipments, which these tests do not create) and the reporting checks (null until reporting is installed).
     */
    public java.util.Map<String, Long> ledgerInvariants() {
        java.util.Map<String, Long> out = invariants();
        out.remove("cash_at_courier_keys_known");
        out.remove("waterfall_bands_sum");
        return out;
    }
}
