package app.mizan.tax;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.LedgerSetup;
import app.mizan.ledger.TestBooks;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.postingrules.PostingRulesets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/** The country-pack installers are idempotent and leave the books the posting worker needs. */
@PlatformDataTest
class TaxAndRulesetInstallersIT {

    @Autowired
    ApplicationContext context;

    long count(String sql, Object id) {
        return owner().sql(sql).param("id", id).query(Long.class).single();
    }

    @Test
    void installersAreIdempotent() {
        TestBooks books = TestBooks.install(context);
        long accounts = count("select count(*) from ledger.account where entity_id = :id", books.entity());
        long periods = count("select count(*) from ledger.fiscal_period where entity_id = :id", books.entity());
        long taxCodes = count("select count(*) from tax.tax_code where tenant_id = :id", books.tenant());
        long rulesets = count("""
                select count(*) from posting.posting_ruleset where entity_id = :id and state = 'ACTIVE'
                """, books.entity());
        assertThat(accounts).isEqualTo(101); // R1 41 + the R2 accounts of r2-integration 5 (chart-eg.json)
        assertThat(taxCodes).isPositive();
        assertThat(rulesets).isEqualTo(2);
        assertThat(count("""
                select count(*) from ledger.fiscal_period where entity_id = :id and kind = 'OPENING' and code = 'OPENING'
                """, books.entity())).isEqualTo(1);
        asSystem(books.transactions(), books.tenant(), status -> {
            context.getBean(LedgerSetup.class).installEntity(books.entity());
            context.getBean(TaxSetup.class).installCountryPack("EG");
            context.getBean(PostingRulesets.class).installSystemRulesets(books.entity());
            return null;
        });
        assertThat(count("select count(*) from ledger.account where entity_id = :id", books.entity()))
                .isEqualTo(accounts);
        assertThat(count("select count(*) from ledger.fiscal_period where entity_id = :id", books.entity()))
                .isEqualTo(periods);
        assertThat(count("select count(*) from tax.tax_code where tenant_id = :id", books.tenant()))
                .isEqualTo(taxCodes);
        assertThat(count("select count(*) from posting.posting_ruleset where entity_id = :id", books.entity()))
                .isEqualTo(rulesets);
    }
}
