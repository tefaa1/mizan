package app.mizan.ledger.web;

import app.mizan.ledger.AccountType;
import app.mizan.ledger.Side;
import java.util.UUID;

/**
 * One account of the chart (screen 17). {@code control}: postings need an open-item key; {@code postable}: false for
 * header accounts; {@code currency}: the only transaction currency the account accepts (null = any);
 * {@code exportable}: false for accounts never exported to the system of record. {@code version} is the ETag value.
 */
public record LedgerAccountDto(
        UUID id,
        String code,
        String systemKey,
        String nameEn,
        String nameAr,
        AccountType type,
        Side normalSide,
        boolean control,
        UUID parentId,
        boolean postable,
        String currency,
        boolean exportable,
        boolean active,
        int version) {
}
