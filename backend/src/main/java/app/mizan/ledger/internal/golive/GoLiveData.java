package app.mizan.ledger.internal.golive;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What the go-live tie-outs and the submission read (docs/spec/ledger.md 11.1), loaded by {@link GoLiveReader}: the
 * latest go-live files, their lines, the entity's chart and the money accounts. Plain data so {@link TieOuts} stays
 * pure.
 */
public record GoLiveData(
        UUID entityId,
        String functionalCurrency,
        LocalDate cutOverDate,
        List<File> files,
        List<TbLine> trialBalance,
        List<ItemLine> items,
        List<ChartAccount> chart,
        List<MoneyAccount> moneyAccounts,
        boolean moneyAccountsAvailable,
        boolean shipmentsAvailable,
        List<String> unknownAwbs) {

    public GoLiveData {
        files = List.copyOf(files);
        trialBalance = List.copyOf(trialBalance);
        items = List.copyOf(items);
        chart = List.copyOf(chart);
        moneyAccounts = List.copyOf(moneyAccounts);
        unknownAwbs = List.copyOf(unknownAwbs);
    }

    /** A published go-live statement (latest revision of its key). */
    public record File(UUID statementId, UUID importFileId, String kind, String fileName, String statementRef,
            int revision, int lineCount, UUID documentId, Instant publishedAt) {
    }

    /** An OPENING_TB line: signed amount = debit - credit. */
    public record TbLine(String accountCode, String accountName, long amountMinor, String currency) {
    }

    /**
     * An OPENING_ITEMS line with its key already built ({@code payload.openItemKey} verbatim, else from the line type).
     */
    public record ItemLine(String lineType, String accountCode, String openItemKey, String providerCode, UUID partyId,
            long amountMinor, String currency, String reference, LocalDate openedOn, String awbNormalized,
            String moneyAccountCode) {
    }

    /** An account of the entity's chart. */
    public record ChartAccount(UUID id, String code, String systemKey, String normalSide, boolean control,
            boolean postable, boolean active) {
    }

    /**
     * A money account of the entity.
     *
     * @param firstStatementOpeningMinor opening balance of its first BANK statement on or after the cut-over, or null
     */
    public record MoneyAccount(String code, UUID ledgerAccountId, Long firstStatementOpeningMinor) {
    }

    public boolean hasTrialBalance() {
        return files.stream().anyMatch(f -> "OPENING_TB".equals(f.kind()));
    }

    public boolean hasItems() {
        return files.stream().anyMatch(f -> "OPENING_ITEMS".equals(f.kind()));
    }
}
