package app.mizan.reporting;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The journals of one export (input of an {@link ExportTemplate}): one posting per line, amounts in minor units.
 *
 * @param accountMap entity setting {@code exports.zohoBooks.accountMap}: account code to the target system's name
 */
public record ExportBatch(UUID entityId, String entityCode, String periodCode, String version, ExportScope scope,
        String functionalCurrency, Map<String, String> accountMap, List<Posting> postings) {

    public ExportBatch {
        accountMap = Map.copyOf(accountMap);
        postings = List.copyOf(postings);
    }

    /** One posting of an exported journal. */
    public record Posting(UUID journalId, String journalNumber, LocalDate journalDate, String journalDescription,
            int lineNo, String accountCode, String accountNameEn, String memo, String partyName, String txnCurrency,
            long txnAmountMinor, long functionalAmountMinor) {
    }
}
