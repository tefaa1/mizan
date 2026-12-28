package app.mizan.ledger;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * System keys of the country-pack chart ({@code ledger.account.system_key}; EG chart in docs/spec/ledger.md 7). Posting
 * rules and event payloads name accounts by these keys, never by code, so a chart can renumber without touching rules.
 */
public final class SystemAccounts {

    /** Control (keys {@code SHIPMENT:}): COD collected by couriers and not yet remitted. EG 1200. */
    public static final String CASH_AT_COURIER = "CASH_AT_COURIER";
    /** Control (keys {@code REMIT:}): remittances verified and not yet received in the bank. EG 1210. */
    public static final String REMITTANCE_IN_TRANSIT = "REMITTANCE_IN_TRANSIT";
    /** Control (keys {@code XFER:}): own transfers between money accounts. EG 1150. */
    public static final String TRANSFERS_IN_TRANSIT = "TRANSFERS_IN_TRANSIT";
    /** Control (keys {@code FEEINV:}): fee VAT waiting for the provider's fee invoice. EG 1410. */
    public static final String INPUT_VAT_PENDING = "INPUT_VAT_PENDING";
    /** Control (keys {@code PROVIDER_AP:}, {@code OVERPAY:}): amounts owed to providers. EG 2100. */
    public static final String PROVIDER_PAYABLE = "PROVIDER_PAYABLE";

    // R2 control accounts (r2a 4.1, r2b 4.1, r2c 2.2)
    public static final String EMPLOYEE_ADVANCES = "EMPLOYEE_ADVANCES";
    public static final String SUPPLIER_ADVANCES = "SUPPLIER_ADVANCES";
    public static final String PAYMENTS_IN_TRANSIT = "PAYMENTS_IN_TRANSIT";
    public static final String ACCOUNTS_PAYABLE = "ACCOUNTS_PAYABLE";
    public static final String EMPLOYEE_PAYABLES = "EMPLOYEE_PAYABLES";
    public static final String REFUNDS_PAYABLE = "REFUNDS_PAYABLE";
    public static final String PAYROLL_PAYABLE = "PAYROLL_PAYABLE";
    public static final String SOCIAL_INSURANCE_PAYABLE = "SOCIAL_INSURANCE_PAYABLE";
    public static final String SALARY_TAX_PAYABLE = "SALARY_TAX_PAYABLE";
    public static final String VAT_PAYABLE = "VAT_PAYABLE";
    public static final String VAT_REFUNDABLE = "VAT_REFUNDABLE";
    public static final String WHT_DUE = "WHT_DUE";
    public static final String PLATFORM_WALLET = "PLATFORM_WALLET";
    public static final String PAYOUT_IN_TRANSIT = "PAYOUT_IN_TRANSIT";
    public static final String GATEWAY_CLEARING = "GATEWAY_CLEARING";
    public static final String CUSTOMER_PREPAYMENTS = "CUSTOMER_PREPAYMENTS";
    public static final String MARKETPLACE_RESERVE = "MARKETPLACE_RESERVE";
    public static final String CHARGEBACKS_IN_DISPUTE = "CHARGEBACKS_IN_DISPUTE";
    // R2 non-control accounts used by Java code
    public static final String WHT_PAYABLE = "WHT_PAYABLE";
    public static final String INPUT_VAT_RC = "INPUT_VAT_RC";
    public static final String OUTPUT_VAT_RC = "OUTPUT_VAT_RC";
    public static final String ACCRUED_COURIER_FEES = "ACCRUED_COURIER_FEES";
    public static final String INVENTORY_SHRINKAGE = "INVENTORY_SHRINKAGE";

    public static final String INVENTORY = "INVENTORY";
    public static final String INPUT_VAT = "INPUT_VAT";
    public static final String SUSPENSE = "SUSPENSE";
    public static final String OUTPUT_VAT = "OUTPUT_VAT";
    public static final String REVERSE_CHARGE_VAT = "REVERSE_CHARGE_VAT";
    public static final String CUSTOMER_DEPOSITS = "CUSTOMER_DEPOSITS";
    /** Offset of the go-live journal; never exported (PRODUCT 4.5). EG 3900. */
    public static final String OPENING_BALANCE_CLEARING = "OPENING_BALANCE_CLEARING";
    /** Offset of bank lines booked in the system of record; never exported. EG 3910. */
    public static final String SOR_CLEARING = "SOR_CLEARING";
    public static final String SALES = "SALES";
    public static final String SALES_RETURNS = "SALES_RETURNS";
    public static final String SHIPPING_INCOME = "SHIPPING_INCOME";
    public static final String REFUSAL_FEE_INCOME = "REFUSAL_FEE_INCOME";
    public static final String COGS = "COGS";
    public static final String BANK_CHARGES = "BANK_CHARGES";
    public static final String COD_LOSSES = "COD_LOSSES";
    public static final String FX_ROUNDING = "FX_ROUNDING";
    public static final String REALIZED_FX = "REALIZED_FX";
    public static final String UNREALIZED_FX = "UNREALIZED_FX";

    /**
     * Pseudo key used by rules for "the money account's own ledger account": resolved from the event's
     * {@code ledgerAccountId} (banking.v_money_account.ledger_account_id), never stored on an account.
     */
    public static final String BANK = "BANK";

    /** Prefix of the per-fee-type courier fee accounts ({@code COURIER_FEES_DELIVERY}, ...). */
    public static final String COURIER_FEES_PREFIX = "COURIER_FEES_";
    /** Prefix of the per-currency trading accounts of the trading-account method ({@code CURRENCY_EXCHANGE_USD}). */
    public static final String CURRENCY_EXCHANGE_PREFIX = "CURRENCY_EXCHANGE_";

    /** Courier fee types of R1 (SPEC 4.3); each maps to {@code COURIER_FEES_<type>}. */
    public static final List<String> FEE_TYPES = List.of("DELIVERY", "COD_COLLECTION", "RETURN", "REFUSAL",
            "WEIGHT_SURCHARGE", "OTHER");

    private SystemAccounts() {
    }

    /** The courier fee account of a fee type ({@code DELIVERY -> COURIER_FEES_DELIVERY}). */
    public static String courierFees(String feeType) {
        String type = Objects.requireNonNull(feeType, "feeType").strip().toUpperCase(Locale.ROOT);
        if (!FEE_TYPES.contains(type)) {
            throw new IllegalArgumentException("Unknown fee type: " + feeType);
        }
        return COURIER_FEES_PREFIX + type;
    }

    /** The trading account of a currency ({@code USD -> CURRENCY_EXCHANGE_USD}). */
    public static String currencyExchange(String currency) {
        String code = Objects.requireNonNull(currency, "currency").strip().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("Not an ISO 4217 code: " + currency);
        }
        return CURRENCY_EXCHANGE_PREFIX + code;
    }
}
