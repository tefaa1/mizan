package app.mizan.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The ledger API's value helpers: event keys, open-item keys, system accounts, drafts. */
class LedgerApiTest {

    static final UUID ID = UUID.fromString("0190f5a2-1b2c-7d3e-8f40-123456789abc");

    @Test
    void eventKeysArePrefixAndIdWithTheShortReturnPickupPrefix() {
        assertThat(BusinessEventTypes.key(BusinessEventTypes.ORDER_DELIVERED, ID)).isEqualTo("OrderDelivered:" + ID);
        assertThat(BusinessEventTypes.key(BusinessEventTypes.RETURN_PICKUP_REFUND_PAID_BY_COURIER, ID))
                .isEqualTo("ReturnPickupRefund:" + ID);
        assertThat(BusinessEventTypes.R1).hasSize(14).doesNotHaveDuplicates();
        assertThat(BusinessEventTypes.R2).hasSize(29).doesNotHaveDuplicates();
        assertThat(BusinessEventTypes.ALL).hasSize(43).doesNotHaveDuplicates();
    }

    @Test
    void openItemKeysFollowSpecShapes() {
        String statementKey = OpenItemKeys.statementKey("SWIFT", "SWF-2026-09");
        assertThat(OpenItemKeys.shipment("SWF100234")).isEqualTo("SHIPMENT:SWF100234");
        assertThat(OpenItemKeys.remit(statementKey)).isEqualTo("REMIT:SWIFT:SWF-2026-09");
        assertThat(OpenItemKeys.providerPayable(statementKey)).isEqualTo("PROVIDER_AP:SWIFT:SWF-2026-09");
        assertThat(OpenItemKeys.overpay(statementKey)).isEqualTo("OVERPAY:SWIFT:SWF-2026-09");
        assertThat(OpenItemKeys.feeInvoice("NILE", YearMonth.of(2026, 11))).isEqualTo("FEEINV:NILE:2026-11");
        assertThat(OpenItemKeys.transfer("FT2611-0042")).isEqualTo("XFER:FT2611-0042");
        assertThat(OpenItemKeys.creditNote("SWIFT", "77")).isEqualTo("REMIT:SWIFT:CN-77");
        assertThat(OpenItemKeys.prefix("REMIT:SWIFT:SWF-2026-09")).isEqualTo("REMIT");
        assertThat(OpenItemKeys.isValid("SHIPMENT:AWB 1")).isFalse();
        assertThat(OpenItemKeys.isValid("shipment:AWB1")).isFalse();
        assertThat(OpenItemKeys.isValid("SHIPMENT:" + "9".repeat(200))).isFalse();
        assertThatThrownBy(() -> OpenItemKeys.shipment("AWB 1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpenItemKeys.shipment("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void systemAccountsNameFeeAndTradingAccounts() {
        assertThat(SystemAccounts.FEE_TYPES).map(SystemAccounts::courierFees).containsExactly(
                "COURIER_FEES_DELIVERY", "COURIER_FEES_COD_COLLECTION", "COURIER_FEES_RETURN", "COURIER_FEES_REFUSAL",
                "COURIER_FEES_WEIGHT_SURCHARGE", "COURIER_FEES_OTHER");
        assertThat(SystemAccounts.courierFees("delivery")).isEqualTo("COURIER_FEES_DELIVERY");
        assertThat(SystemAccounts.currencyExchange("usd")).isEqualTo("CURRENCY_EXCHANGE_USD");
        assertThatThrownBy(() -> SystemAccounts.courierFees("FUEL")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void draftsValidateTheirShape() {
        LocalDate date = LocalDate.of(2026, 11, 5);
        BusinessEventDraft draft = BusinessEventDraft.of(ID, BusinessEventTypes.CASH_COLLECTED, date, "commerce",
                "shipment", ID, Map.of("amountMinor", 1));
        assertThat(draft.eventKey()).isEqualTo("CashCollected:" + ID);
        assertThatThrownBy(() -> new BusinessEventDraft(ID, "cash collected", "CashCollected:" + ID, date, "commerce",
                "shipment", ID, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BusinessEventDraft(ID, "CashCollected", "CashCollected: x", date, "commerce",
                "shipment", ID, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BusinessEventDraft(ID, "CashCollected", "CashCollected:x", date, "Commerce",
                "shipment", ID, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BusinessEventDraft(ID, "CashCollected", "CashCollected:x", null, "commerce",
                "shipment", ID, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void sidesAndLineKinds() {
        assertThat(Side.of(-1)).isEqualTo(Side.CREDIT);
        assertThat(Side.of(0)).isEqualTo(Side.DEBIT);
        assertThat(Side.CREDIT.sign()).isEqualTo(-1);
        assertThat(AccountType.INCOME.usualSide()).isEqualTo(Side.CREDIT);
        assertThat(LineKind.NORMAL.mayBeFunctionalOnly()).isFalse();
        assertThat(LineKind.FX_ROUNDING.mayBeFunctionalOnly()).isTrue();
        assertThat(LedgerJobs.postEventsLockName(ID)).isEqualTo("ledger.post-events:" + ID);
    }

    @Test
    void claimKeysAndControlAccountsOfPrefixes() {
        assertThat(OpenItemKeys.claimRecovery("SWIFT", "CLM-2026-0004")).isEqualTo("REMIT:SWIFT:CLAIM-CLM-2026-0004");
        assertThat(OpenItemKeys.controlAccountOf("SHIPMENT:AWB1")).isEqualTo(SystemAccounts.CASH_AT_COURIER);
        assertThat(OpenItemKeys.controlAccountOf("REMIT:SWIFT:CN-7")).isEqualTo(SystemAccounts.REMITTANCE_IN_TRANSIT);
        assertThat(OpenItemKeys.controlAccountOf("OVERPAY:SWIFT:X")).isEqualTo(SystemAccounts.PROVIDER_PAYABLE);
        assertThat(OpenItemKeys.controlAccountOf("PROVIDER_AP:SWIFT:X")).isEqualTo(SystemAccounts.PROVIDER_PAYABLE);
        assertThat(OpenItemKeys.controlAccountOf("FEEINV:NILE:2026-11")).isEqualTo(SystemAccounts.INPUT_VAT_PENDING);
        assertThat(OpenItemKeys.controlAccountOf("XFER:FT1")).isEqualTo(SystemAccounts.TRANSFERS_IN_TRANSIT);
        assertThat(OpenItemKeys.controlAccountOf("BILL:1")).isEqualTo("ACCOUNTS_PAYABLE");
        assertThat(OpenItemKeys.controlAccountOf("EVID:1")).isEqualTo("INPUT_VAT_PENDING");
        assertThat(OpenItemKeys.controlAccountOf("WALLET:X")).isEqualTo("PLATFORM_WALLET");
        assertThat(OpenItemKeys.ALL_PREFIXES).hasSize(25).doesNotHaveDuplicates();
        assertThatThrownBy(() -> OpenItemKeys.controlAccountOf("NOPE:1")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void lineDraftsNeedAKeyForAnOverflow() {
        JournalComposer.BySystemKey cash = new JournalComposer.BySystemKey(SystemAccounts.CASH_AT_COURIER);
        JournalComposer.Overflow overpay = new JournalComposer.Overflow(
                new JournalComposer.BySystemKey(SystemAccounts.PROVIDER_PAYABLE), "OVERPAY:SWIFT:SWF-2026-10");
        assertThat(JournalComposer.LineDraft.of(cash, -125_050, "SHIPMENT:AWB1").kind()).isEqualTo(LineKind.NORMAL);
        assertThatThrownBy(() -> new JournalComposer.LineDraft(cash, null, -1, null, null, overpay, null, null,
                LineKind.NORMAL, null, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
