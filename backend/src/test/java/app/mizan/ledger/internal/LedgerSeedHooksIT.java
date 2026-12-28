package app.mizan.ledger.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.EgEventPayloads;
import app.mizan.ledger.LedgerSeedHooks;
import app.mizan.ledger.TestBooks;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/** The seed hooks (docs/spec/ledger.md "Seed hooks") post and number synchronously, in the caller's transaction. */
@PlatformDataTest
class LedgerSeedHooksIT {

    @Autowired
    ApplicationContext context;

    @Autowired
    LedgerSeedHooks hooks;

    @Autowired
    BusinessEvents events;

    @Test
    void postPendingNowPostsEveryBatchAndNumbers() {
        TestBooks books = TestBooks.install(context);
        EgEventPayloads p = books.payloads();
        Integer processed = asSystem(books.transactions(), books.tenant(), status -> {
            for (int i = 0; i < 230; i++) {
                UUID source = Ids.newId();
                events.submit(new BusinessEventDraft(books.entity(), "CashCollected", "CashCollected:" + source,
                        EgEventPayloads.DAY, "test", "test", source, p.cashCollected(source, "SWFS" + i)));
            }
            return hooks.postPendingNow();
        });
        assertThat(processed).isEqualTo(230);
        assertThat(owner().sql("""
                        select count(*) from ledger.journal where entity_id = :e and number is not null
                        """).param("e", books.entity()).query(Long.class).single()).isEqualTo(230L);
        Integer again = asSystem(books.transactions(), books.tenant(), status -> hooks.postPendingNow());
        assertThat(again).isZero();
        Integer numbered = asSystem(books.transactions(), books.tenant(),
                status -> hooks.numberJournalsNow(books.entity()));
        assertThat(numbered).isZero();
    }
}
