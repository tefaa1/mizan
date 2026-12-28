package app.mizan.ledger;

import java.time.YearMonth;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Open-item keys (SPEC 4.3): {@code PREFIX:value}, no whitespace, at most 200 characters. Producers build keys only
 * through these helpers so that every module agrees on them. Values are taken as given (case included): pass the
 * normalized AWB ({@code commerce.v_shipment.awb_normalized}) and statement keys built by {@link #statementKey}.
 */
public final class OpenItemKeys {

    /** Cash at courier per parcel: {@code SHIPMENT:{awb}} (account CASH_AT_COURIER). */
    public static final String SHIPMENT = "SHIPMENT";
    /** Remittance in transit per statement: {@code REMIT:{statementKey}} (account REMITTANCE_IN_TRANSIT). */
    public static final String REMIT = "REMIT";
    /** Deficit statement owed to the provider: {@code PROVIDER_AP:{statementKey}} (account PROVIDER_PAYABLE). */
    public static final String PROVIDER_AP = "PROVIDER_AP";
    /** Amount a provider paid beyond what was open: {@code OVERPAY:{statementKey}} (account PROVIDER_PAYABLE). */
    public static final String OVERPAY = "OVERPAY";
    /** Fee VAT waiting for the provider's monthly fee invoice: {@code FEEINV:{providerCode}:{yyyy-mm}}. */
    public static final String FEEINV = "FEEINV";
    /** Own transfer between money accounts: {@code XFER:{reference}} (account TRANSFERS_IN_TRANSIT). */
    public static final String XFER = "XFER";

    // R2a (r2a 4.1)
    /** Employee advance: {@code ADV:{paymentId}} (EMPLOYEE_ADVANCES). */
    public static final String ADV = "ADV";
    /** Supplier prepayment: {@code SUPADV:{paymentId}} (SUPPLIER_ADVANCES). */
    public static final String SUPADV = "SUPADV";
    /** Payment released and not yet cleared by the bank: {@code PAY:{runNumber or paymentNumber}:{paymentId}} (PAYMENTS_IN_TRANSIT). */
    public static final String PAY = "PAY";
    /** Supplier bill: {@code BILL:{billId}} (ACCOUNTS_PAYABLE). */
    public static final String BILL = "BILL";
    /** Expense claim owed to an employee: {@code EMP:{billId}} (EMPLOYEE_PAYABLES). */
    public static final String EMP = "EMP";
    /** Customer refund owed: {@code REFUND:{orderId}} (REFUNDS_PAYABLE). */
    public static final String REFUND = "REFUND";
    /** Net salaries of a month: {@code PAYROLL:{periodCode}} (PAYROLL_PAYABLE). */
    public static final String PAYROLL = "PAYROLL";
    /** Social insurance of a month: {@code SI:{periodCode}} (SOCIAL_INSURANCE_PAYABLE). */
    public static final String SI = "SI";
    /** Salary tax of a month: {@code SALTAX:{periodCode}} (SALARY_TAX_PAYABLE). */
    public static final String SALTAX = "SALTAX";
    /** Bill VAT waiting for the e-invoice: {@code EVID:{billId}} (INPUT_VAT_PENDING, next to FEEINV). */
    public static final String EVID = "EVID";
    // R2b (r2b 11.1)
    /** VAT owed to the authority: {@code TAX:{authorityCode}:{periodCode}} (VAT_PAYABLE). */
    public static final String TAX = "TAX";
    /** VAT refundable by the authority: {@code TAXREF:{authorityCode}:{periodCode}} (VAT_REFUNDABLE). */
    public static final String TAXREF = "TAXREF";
    /** Withholding tax owed: {@code WHT:{authorityCode}:{periodCode}} (WHT_DUE). */
    public static final String WHT = "WHT";
    // R2c (r2c 2.2)
    /** Platform wallet balance: {@code WALLET:{providerCode}} (PLATFORM_WALLET). */
    public static final String WALLET = "WALLET";
    /** Payout in transit: {@code PAYOUT:{providerCode}:{payoutRef}} (PAYOUT_IN_TRANSIT). */
    public static final String PAYOUT = "PAYOUT";
    /** Gateway transaction: {@code PSPTX:{providerCode}:{transactionRef}} (GATEWAY_CLEARING). */
    public static final String PSPTX = "PSPTX";
    /** Customer prepayment of an order: {@code DEPOSIT:{orderId}} (CUSTOMER_PREPAYMENTS). */
    public static final String DEPOSIT = "DEPOSIT";
    /** Marketplace reserve held: {@code RESERVE:{statementKey}} (MARKETPLACE_RESERVE). */
    public static final String RESERVE = "RESERVE";
    /** Chargeback in dispute: {@code CHARGEBACK:{providerCode}:{caseRef}} (CHARGEBACKS_IN_DISPUTE). */
    public static final String CHARGEBACK = "CHARGEBACK";

    /** Every known prefix (R1 and R2), in r2-integration 4.4 order. */
    public static final java.util.List<String> ALL_PREFIXES = java.util.List.of(SHIPMENT, REMIT, PROVIDER_AP, OVERPAY,
            FEEINV, XFER, ADV, SUPADV, PAY, BILL, EMP, REFUND, PAYROLL, SI, SALTAX, EVID, TAX, TAXREF, WHT, WALLET,
            PAYOUT, PSPTX, DEPOSIT, RESERVE, CHARGEBACK);

    /** Longest accepted key (the column checks allow 200 characters). */
    public static final int MAX_LENGTH = 200;

    private static final Pattern KEY = Pattern.compile("^[A-Z][A-Z_]*:\\S+$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s");

    private OpenItemKeys() {
    }

    /** {@code SHIPMENT:{awb}}. */
    public static String shipment(String awb) {
        return of(SHIPMENT, awb);
    }

    /** The statement key {@code {providerCode}:{statementRef}} used inside REMIT, PROVIDER_AP and OVERPAY keys. */
    public static String statementKey(String providerCode, String statementRef) {
        return value(providerCode, "providerCode") + ":" + value(statementRef, "statementRef");
    }

    /** {@code REMIT:{statementKey}}. */
    public static String remit(String statementKey) {
        return of(REMIT, statementKey);
    }

    /** {@code REMIT:{providerCode}:CN-{number}}: a credit note recovered from a claim (ClaimRecovered). */
    public static String creditNote(String providerCode, String number) {
        return of(REMIT, value(providerCode, "providerCode") + ":CN-" + value(number, "number"));
    }

    /**
     * {@code REMIT:{providerCode}:CLAIM-{claimNumber}}: a claim recovery the provider settles later through a statement
     * adjustment (CLAIM_RECOVERY), a bank transfer or a lump sum (ClaimRecovered {@code receivableKey}).
     */
    public static String claimRecovery(String providerCode, String claimNumber) {
        return of(REMIT, value(providerCode, "providerCode") + ":CLAIM-" + value(claimNumber, "claimNumber"));
    }

    /**
     * The system key of the control account that carries a key's prefix in the EG and KSA charts (docs/spec/ledger.md 3,
     * r2-integration 4.4 for the R2 prefixes):
     * SHIPMENT on CASH_AT_COURIER, REMIT on REMITTANCE_IN_TRANSIT, PROVIDER_AP and OVERPAY on PROVIDER_PAYABLE, FEEINV
     * on INPUT_VAT_PENDING, XFER on TRANSFERS_IN_TRANSIT.
     *
     * @throws IllegalArgumentException for an invalid key or an unknown prefix
     */
    public static String controlAccountOf(String key) {
        return switch (prefix(key)) {
            case SHIPMENT -> SystemAccounts.CASH_AT_COURIER;
            case REMIT -> SystemAccounts.REMITTANCE_IN_TRANSIT;
            case PROVIDER_AP, OVERPAY -> SystemAccounts.PROVIDER_PAYABLE;
            case FEEINV, EVID -> SystemAccounts.INPUT_VAT_PENDING;
            case XFER -> SystemAccounts.TRANSFERS_IN_TRANSIT;
            case ADV -> SystemAccounts.EMPLOYEE_ADVANCES;
            case SUPADV -> SystemAccounts.SUPPLIER_ADVANCES;
            case PAY -> SystemAccounts.PAYMENTS_IN_TRANSIT;
            case BILL -> SystemAccounts.ACCOUNTS_PAYABLE;
            case EMP -> SystemAccounts.EMPLOYEE_PAYABLES;
            case REFUND -> SystemAccounts.REFUNDS_PAYABLE;
            case PAYROLL -> SystemAccounts.PAYROLL_PAYABLE;
            case SI -> SystemAccounts.SOCIAL_INSURANCE_PAYABLE;
            case SALTAX -> SystemAccounts.SALARY_TAX_PAYABLE;
            case TAX -> SystemAccounts.VAT_PAYABLE;
            case TAXREF -> SystemAccounts.VAT_REFUNDABLE;
            case WHT -> SystemAccounts.WHT_DUE;
            case WALLET -> SystemAccounts.PLATFORM_WALLET;
            case PAYOUT -> SystemAccounts.PAYOUT_IN_TRANSIT;
            case PSPTX -> SystemAccounts.GATEWAY_CLEARING;
            case DEPOSIT -> SystemAccounts.CUSTOMER_PREPAYMENTS;
            case RESERVE -> SystemAccounts.MARKETPLACE_RESERVE;
            case CHARGEBACK -> SystemAccounts.CHARGEBACKS_IN_DISPUTE;
            default -> throw new IllegalArgumentException("No control account carries the prefix of " + key);
        };
    }

    /** {@code PROVIDER_AP:{statementKey}}. */
    public static String providerPayable(String statementKey) {
        return of(PROVIDER_AP, statementKey);
    }

    /** {@code OVERPAY:{statementKey}}. */
    public static String overpay(String statementKey) {
        return of(OVERPAY, statementKey);
    }

    /** {@code FEEINV:{providerCode}:{yyyy-mm}}. */
    public static String feeInvoice(String providerCode, YearMonth month) {
        Objects.requireNonNull(month, "month");
        return of(FEEINV, value(providerCode, "providerCode") + ":" + month);
    }

    /** {@code XFER:{reference}}. */
    public static String transfer(String reference) {
        return of(XFER, reference);
    }

    // ------------------------------------------------------------------ R2 builders

    /** {@code ADV:{paymentId}}. */
    public static String advance(java.util.UUID paymentId) {
        return of(ADV, String.valueOf(paymentId));
    }

    /** {@code SUPADV:{paymentId}}. */
    public static String supplierAdvance(java.util.UUID paymentId) {
        return of(SUPADV, String.valueOf(paymentId));
    }

    /** {@code PAY:{runNumber}:{number}} for a transfer in a run, {@code PAY:{number}} outside a run (runNumber null). */
    public static String paymentInTransit(String runNumber, String paymentNumber) {
        return of(PAY, (runNumber == null ? "" : value(runNumber, "runNumber") + ":") + value(paymentNumber, "number"));
    }

    /** {@code PAY:CHQ:{moneyAccountCode}:{chequeNumber}}. */
    public static String chequeInTransit(String moneyAccountCode, String chequeNumber) {
        return of(PAY, "CHQ:" + value(moneyAccountCode, "moneyAccountCode") + ":" + value(chequeNumber, "chequeNumber"));
    }

    /** {@code BILL:{billId}}. */
    public static String bill(java.util.UUID billId) {
        return of(BILL, String.valueOf(billId));
    }

    /** {@code EMP:{billId}}. */
    public static String employeeClaim(java.util.UUID billId) {
        return of(EMP, String.valueOf(billId));
    }

    /** {@code REFUND:{orderId}}. */
    public static String refund(java.util.UUID orderId) {
        return of(REFUND, String.valueOf(orderId));
    }

    /** {@code PAYROLL:{periodCode}}. */
    public static String payroll(String periodCode) {
        return of(PAYROLL, periodCode);
    }

    /** {@code SI:{periodCode}}. */
    public static String socialInsurance(String periodCode) {
        return of(SI, periodCode);
    }

    /** {@code SALTAX:{periodCode}}. */
    public static String salaryTax(String periodCode) {
        return of(SALTAX, periodCode);
    }

    /** {@code EVID:{billId}}. */
    public static String evidence(java.util.UUID billId) {
        return of(EVID, String.valueOf(billId));
    }

    /** {@code TAX:{authorityCode}:{periodCode}}. */
    public static String vatPayable(String authorityCode, String periodCode) {
        return of(TAX, value(authorityCode, "authorityCode") + ":" + value(periodCode, "periodCode"));
    }

    /** {@code TAXREF:{authorityCode}:{periodCode}}. */
    public static String vatRefundable(String authorityCode, String periodCode) {
        return of(TAXREF, value(authorityCode, "authorityCode") + ":" + value(periodCode, "periodCode"));
    }

    /** {@code WHT:{authorityCode}:{periodCode}}. */
    public static String withholding(String authorityCode, String periodCode) {
        return of(WHT, value(authorityCode, "authorityCode") + ":" + value(periodCode, "periodCode"));
    }

    /** {@code WALLET:{providerCode}}. */
    public static String wallet(String providerCode) {
        return of(WALLET, providerCode);
    }

    /** {@code PAYOUT:{providerCode}:{payoutRef}}. */
    public static String payout(String providerCode, String payoutRef) {
        return of(PAYOUT, value(providerCode, "providerCode") + ":" + value(payoutRef, "payoutRef"));
    }

    /** {@code PSPTX:{providerCode}:{transactionRef}}. */
    public static String gatewayTransaction(String providerCode, String transactionRef) {
        return of(PSPTX, value(providerCode, "providerCode") + ":" + value(transactionRef, "transactionRef"));
    }

    /** {@code DEPOSIT:{orderId}}. */
    public static String deposit(java.util.UUID orderId) {
        return of(DEPOSIT, String.valueOf(orderId));
    }

    /** {@code RESERVE:{statementKey}}. */
    public static String reserve(String statementKey) {
        return of(RESERVE, statementKey);
    }

    /** {@code CHARGEBACK:{providerCode}:{caseRef}}. */
    public static String chargeback(String providerCode, String caseRef) {
        return of(CHARGEBACK, value(providerCode, "providerCode") + ":" + value(caseRef, "caseRef"));
    }

    /** The prefix of a key ({@code SHIPMENT} for {@code SHIPMENT:AWB1}). */
    public static String prefix(String key) {
        requireValid(key);
        return key.substring(0, key.indexOf(':'));
    }

    /** True when {@code key} has the open-item key shape. */
    public static boolean isValid(String key) {
        return key != null && key.length() <= MAX_LENGTH && KEY.matcher(key).matches();
    }

    /** Returns {@code key} or throws {@link IllegalArgumentException} when it does not have the key shape. */
    public static String requireValid(String key) {
        if (!isValid(key)) {
            throw new IllegalArgumentException("Not an open-item key (PREFIX:value, no whitespace): " + key);
        }
        return key;
    }

    private static String of(String prefix, String value) {
        return requireValid(prefix + ":" + value(value, "value"));
    }

    private static String value(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isEmpty() || WHITESPACE.matcher(value).find()) {
            throw new IllegalArgumentException(name + " must be non-empty and contain no whitespace: '" + value + "'");
        }
        return value;
    }
}
