package app.mizan.intake;

import java.time.LocalDate;
import java.util.Objects;

/**
 * One open item at cut-over (kind OPENING_ITEMS, PRODUCT 4.5 step 4): cash at courier per AWB, a remittance in
 * transit, a provider payable or a bank balance, in the shape the ledger's go-live reads (docs/spec/ledger.md section
 * 11.1). The ledger turns it into an opening open item and ties the items out against the opening trial balance's
 * control accounts.
 *
 * @param lineNo           position in the file
 * @param itemType         what the item is; also the line's {@code line_type}
 * @param accountCode      the control account it details (as printed in the opening TB)
 * @param providerCode     provider party code (PENDING_COD, REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE)
 * @param awb              the parcel (PENDING_COD)
 * @param orderNumber      the order number, if printed (PENDING_COD)
 * @param statementRef     the provider's statement ref (REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE); {@code reference}
 * @param periodStart      that statement's period start, if printed
 * @param periodEnd        that statement's period end, if printed
 * @param moneyAccountCode the merchant's money account code (BANK_BALANCE)
 * @param bankName         bank name as printed (BANK_BALANCE); {@code description}
 * @param itemDate         delivered on (PENDING_COD), statement date (REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE) or
 *                         balance date (BANK_BALANCE) ({@code txn_date})
 * @param currency         ISO 4217 code
 * @param amountMinor      the item's amount, signed as the control account's balance (positive = debit)
 * @param openItemKey      the open-item key, when the file states one (the ledger then uses it verbatim)
 */
public record OpeningItemLine(
        int lineNo,
        OpenItemType itemType,
        String accountCode,
        String providerCode,
        String awb,
        String orderNumber,
        String statementRef,
        LocalDate periodStart,
        LocalDate periodEnd,
        String moneyAccountCode,
        String bankName,
        LocalDate itemDate,
        String currency,
        long amountMinor,
        String openItemKey) implements CanonicalLine {

    public OpeningItemLine {
        Lines.requireLineNo(lineNo);
        Objects.requireNonNull(itemType, "itemType");
        Lines.requireText(accountCode, "accountCode");
        Lines.requireCurrency(currency);
        switch (itemType) {
            case PENDING_COD -> {
                Lines.requireText(awb, "awb");
                Lines.requireText(providerCode, "providerCode");
            }
            case REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE -> {
                Lines.requireText(statementRef, "statementRef");
                Lines.requireText(providerCode, "providerCode");
            }
            case BANK_BALANCE -> Lines.requireText(moneyAccountCode, "moneyAccountCode");
        }
    }

    @Override
    public LineType lineType() {
        return itemType.lineType();
    }

    @Override
    public LocalDate txnDate() {
        return itemDate;
    }

    /** {@code reference}: the statement ref (remittance items), the money account (bank balances) or the order number. */
    @Override
    public String reference() {
        if (statementRef != null) {
            return statementRef;
        }
        if (moneyAccountCode != null) {
            return moneyAccountCode;
        }
        return orderNumber;
    }

    @Override
    public String description() {
        return bankName;
    }
}
