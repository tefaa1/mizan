package app.mizan.ledger.internal;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.LedgerTopic;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** The {@code ledger} topic is coalesced per entity and never loses a posting (r3.md 13). */
class PostedFeedTest {

    @Test
    void aBurstBecomesFewEventsWithEveryJournalCounted() throws Exception {
        List<LedgerTopic.Posted> events = new CopyOnWriteArrayList<>();
        PostedFeed feed = new PostedFeed((tenant, event) -> events.add(event), Duration.ofMillis(200));
        UUID tenant = UUID.randomUUID();
        UUID entity = UUID.randomUUID();

        for (int i = 0; i < 50; i++) {
            feed.posted(tenant, entity, 2);
        }
        for (int i = 0; i < 100 && journals(events) < 100; i++) {
            Thread.sleep(20);
        }

        assertThat(journals(events)).isEqualTo(100);
        assertThat(events).hasSizeLessThanOrEqualTo(3).allSatisfy(e -> assertThat(e.entityId()).isEqualTo(entity));
    }

    private static int journals(List<LedgerTopic.Posted> events) {
        return events.stream().mapToInt(LedgerTopic.Posted::journals).sum();
    }
}
