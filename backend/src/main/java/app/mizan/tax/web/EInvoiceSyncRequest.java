package app.mizan.tax.web;

import java.time.LocalDate;

/**
 * {@code POST /api/e-invoices} JSON form (r2a T2): {@code {action: "SYNC", direction: RECEIVED | SENT, from?, to?}}.
 *
 * <p>Contract record of the R2 contracts phase: members after {@code action} were added by lane TAX.
 */
public record EInvoiceSyncRequest(
        String action,
        String direction,
        LocalDate from,
        LocalDate to) {
}
