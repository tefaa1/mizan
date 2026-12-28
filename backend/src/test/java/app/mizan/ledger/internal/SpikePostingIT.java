package app.mizan.ledger.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.JournalComposer.BySystemKey;
import app.mizan.ledger.JournalComposer.LineDraft;
import app.mizan.ledger.JournalKind;
import app.mizan.ledger.TestBooks;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spike (a), docs/spec/ledger.md 9.10: at least 50,000 postings through the real posting path (resolution, open-item
 * locking and walk, the one set-based statement with its triggers) in batches of 500 journals, one transaction each,
 * as the posting worker writes them. Writes {@code target/artifacts/spike-a-posting.json}. The target is 5,000
 * postings/s; the test asserts only correctness and records the measured rate (machines differ).
 */
@Tag("spike")
@PlatformDataTest
class SpikePostingIT {

    static final int JOURNALS = 17_000;
    static final int BATCH = 500;
    static final LocalDate DAY = LocalDate.of(2026, 11, 20);

    @Autowired
    ApplicationContext context;

    @Autowired
    PostingService posting;

    @Test
    void fiftyThousandPostings() throws Exception {
        TestBooks books = TestBooks.install(context);
        long postings = 0;
        long[] phases = new long[3];
        long start = System.nanoTime();
        for (int from = 0; from < JOURNALS; from += BATCH) {
            int first = from;
            postings += asSystem(books.transactions(), books.tenant(), status -> {
                long t0 = System.nanoTime();
                PostingService.Batch batch = posting.batch(books.tenant());
                for (int i = first; i < Math.min(first + BATCH, JOURNALS); i++) {
                    long cod = 10_000 + (i % 977) * 100L;
                    long vat = cod * 14 / 114;
                    List<LineDraft> lines = new ArrayList<>();
                    lines.add(LineDraft.of(new BySystemKey("CASH_AT_COURIER"), cod, "SHIPMENT:SPIKE" + i));
                    lines.add(LineDraft.of(new BySystemKey("SALES"), -(cod - vat), null));
                    lines.add(LineDraft.of(new BySystemKey("OUTPUT_VAT"), -vat, null));
                    batch.add(new PostingService.Header(books.entity(), JournalKind.RULE, "ledger", "spike", null,
                            null, null, null, null, null, "spike journal " + i, DAY, false, null), lines, null);
                }
                long t1 = System.nanoTime();
                batch.prepare();
                long t2 = System.nanoTime();
                int written = batch.write();
                phases[0] += t1 - t0;
                phases[1] += t2 - t1;
                phases[2] += System.nanoTime() - t2;
                assertThat(batch.items()).allSatisfy(item -> assertThat(item.failure()).isEmpty());
                return written;
            });
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        double rate = postings / seconds;

        long postingRows = owner().sql("select count(*) from ledger.posting where entity_id = :e")
                .param("e", books.entity()).query(Long.class).single();
        long journalRows = owner().sql("select count(*) from ledger.journal where entity_id = :e")
                .param("e", books.entity()).query(Long.class).single();
        long openItemRows = owner().sql("select count(*) from ledger.open_item where entity_id = :e")
                .param("e", books.entity()).query(Long.class).single();
        assertThat(postings).isGreaterThanOrEqualTo(50_000L);
        assertThat(postingRows).isEqualTo(postings);
        assertThat(journalRows).isEqualTo(JOURNALS);
        assertThat(openItemRows).isEqualTo(JOURNALS);
        assertThat(books.ledgerInvariants()).allSatisfy((check, violations) ->
                assertThat(violations).as(check).isIn(0L, null));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("spike", "a-posting");
        report.put("postings", postings);
        report.put("journals", journalRows);
        report.put("batchJournals", BATCH);
        report.put("seconds", Math.round(seconds * 1000) / 1000.0);
        report.put("postingsPerSecond", Math.round(rate));
        report.put("targetPostingsPerSecond", 5_000);
        report.put("meetsTarget", rate >= 5_000);
        report.put("phaseSeconds", Map.of("resolve", phases[0] / 1e9, "lockAndWalk", phases[1] / 1e9,
                "statement", phases[2] / 1e9, "commitAndOther", seconds - (phases[0] + phases[1] + phases[2]) / 1e9));
        report.put("rowCounts", Map.of("ledger.posting", postingRows, "ledger.journal", journalRows,
                "ledger.open_item", openItemRows));
        report.put("date", LocalDate.now().toString());
        report.put("java.version", System.getProperty("java.version"));
        report.put("os.name", System.getProperty("os.name"));
        report.put("processors", Runtime.getRuntime().availableProcessors());
        Path out = Path.of("target", "artifacts", "spike-a-posting.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, JsonMapper.builder().build().writerWithDefaultPrettyPrinter()
                .writeValueAsString(report));
        System.out.printf("spike (a): %d postings in %.2f s = %.0f postings/s%n", postings, seconds, rate);
    }
}
