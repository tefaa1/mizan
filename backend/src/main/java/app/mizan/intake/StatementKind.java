package app.mizan.intake;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * What a statement is (PRODUCT module 4). All fifteen kinds are valid in the schema; the R1 pipeline processes the
 * five with {@link #supportedInR1()} and refuses the others with {@code kind_not_supported} until their release adds
 * a line record and a consumer.
 */
public enum StatementKind {

    /** Courier or aggregator remittance statement (COD collected, fees, VAT, net payable per parcel). */
    REMITTANCE(true, IntakeJobs.SETTLEMENT_PROCESS_STATEMENT),
    /** Platform wallet settlement statement (R2c). */
    WALLET(true, IntakeJobs.SETTLEMENT_PROCESS_STATEMENT),
    /** Card gateway payout report (R2c). */
    PAYOUT(true, IntakeJobs.SETTLEMENT_PROCESS_STATEMENT),
    /** Marketplace settlement statement (R2c). */
    MARKETPLACE(true, IntakeJobs.SETTLEMENT_PROCESS_STATEMENT),
    /** Bank account statement (XLSX template or MT940). */
    BANK(true, IntakeJobs.BANKING_PROCESS_STATEMENT),
    /** Company card statement (R2). */
    CARD(true, IntakeJobs.BANKING_PROCESS_STATEMENT),
    /** Cash box count sheet (R2a). */
    CASH_COUNT(true, IntakeJobs.BANKING_PROCESS_STATEMENT),
    /** A courier's answer to a claim: decision, reason code and accepted amount per AWB. */
    COURIER_RESPONSE(true, IntakeJobs.DISPUTES_PROCESS_RESPONSE),
    /** Go-live opening trial balance (control accounts). */
    OPENING_TB(true, IntakeJobs.LEDGER_GOLIVE_FILE_PUBLISHED),
    /** Go-live open items (pending COD per AWB, remittances in transit, bank balances, provider payables). */
    OPENING_ITEMS(true, IntakeJobs.LEDGER_GOLIVE_FILE_PUBLISHED),
    /** Payroll export (R2c forecast). */
    PAYROLL(true, IntakeJobs.PAYABLES_PROCESS_PAYROLL),
    /** Stock snapshot (R2b inventory true-up). */
    STOCK_SNAPSHOT(true, IntakeJobs.CLOSE_PROCESS_STOCK_SNAPSHOT),
    /** Ad platform spend report (R2b). */
    AD_SPEND(true, IntakeJobs.PROFITABILITY_PROCESS_AD_SPEND),
    /** Issued e-documents export of the tax authority portal (R2b coverage). */
    ISSUED_DOCUMENTS(true, IntakeJobs.TAX_PROCESS_ISSUED_DOCUMENTS),
    /** A provider's reported balance (R2a courier balance tie-out). */
    BALANCE_REPORT(true, null);

    private final boolean supportedInR1;
    private final String publishJobType;

    StatementKind(boolean supportedInR1, String publishJobType) {
        this.supportedInR1 = supportedInR1;
        this.publishJobType = publishJobType;
    }

    /**
     * Whether the pipeline parses, verifies and publishes this kind: since R2 every kind (the name is kept for the
     * frozen API).
     */
    public boolean supported() {
        return supportedInR1;
    }

    /** Whether the R1 pipeline parses, verifies and publishes this kind. */
    public boolean supportedInR1() {
        return supportedInR1;
    }

    /**
     * The job intake enqueues (payload {@link StatementPublished}) when a statement of this kind is published (SPEC
     * 4.2); empty for kinds without a consumer yet.
     */
    public Optional<String> publishJobType() {
        return Optional.ofNullable(publishJobType);
    }

    /** Whether every statement of this kind names a counterparty party (a provider, bank or authority). */
    public boolean requiresCounterparty() {
        return switch (this) {
            case OPENING_TB, OPENING_ITEMS, CASH_COUNT, PAYROLL, STOCK_SNAPSHOT, ISSUED_DOCUMENTS -> false;
            default -> true;
        };
    }

    /** The line types a statement of this kind may contain (empty for kinds the R1 pipeline does not support). */
    public Set<LineType> lineTypes() {
        return switch (this) {
            case REMITTANCE -> EnumSet.of(LineType.PARCEL, LineType.ADJUSTMENT);
            case BANK -> EnumSet.of(LineType.CREDIT, LineType.DEBIT);
            case COURIER_RESPONSE -> EnumSet.of(LineType.RESPONSE);
            case OPENING_TB -> EnumSet.of(LineType.TB);
            case OPENING_ITEMS -> EnumSet.of(LineType.PENDING_COD, LineType.REMITTANCE_IN_TRANSIT,
                    LineType.PROVIDER_PAYABLE, LineType.BANK_BALANCE);
            case CARD -> EnumSet.of(LineType.CREDIT, LineType.DEBIT);
            case CASH_COUNT -> EnumSet.of(LineType.COUNT);
            case PAYROLL -> EnumSet.of(LineType.PAYROLL);
            case BALANCE_REPORT -> EnumSet.of(LineType.BALANCE);
            case STOCK_SNAPSHOT -> EnumSet.of(LineType.STOCK);
            case ISSUED_DOCUMENTS -> EnumSet.of(LineType.DOCUMENT);
            case AD_SPEND -> EnumSet.of(LineType.SPEND);
            case WALLET -> EnumSet.copyOf(WalletLine.TYPES);
            case PAYOUT -> EnumSet.copyOf(PayoutLine.TYPES);
            case MARKETPLACE -> EnumSet.copyOf(MarketplaceLine.TYPES);
        };
    }
}
