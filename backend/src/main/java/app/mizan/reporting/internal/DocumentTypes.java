package app.mizan.reporting.internal;

/**
 * The document type of a statement-of-account line from its business event type, with English and Arabic labels
 * for the bilingual print view.
 */
public enum DocumentTypes {
    OPENING("Opening balance at go-live", "رصيد افتتاحي"),
    DELIVERY("Delivery (COD collected)", "تسليم - تحصيل عند الاستلام"),
    REFUSAL_FEE("Refusal fee collected", "رسوم رفض محصلة"),
    CASH_COLLECTION("Cash collection", "تحصيل نقدي"),
    EXCHANGE("Exchange delivered", "استبدال"),
    RETURN_PICKUP("Return pickup refund", "استرداد مرتجع"),
    REMITTANCE("Remittance statement", "كشف تسوية"),
    REMITTANCE_REVISION("Remittance statement revision", "تعديل كشف تسوية"),
    BANK_RECEIPT("Bank receipt", "تحويل وارد"),
    BANK_PAYMENT("Bank payment", "تحويل صادر"),
    BANK_REVERSAL("Bank match reversed", "إلغاء مطابقة بنكية"),
    CLAIM_RECOVERY("Claim recovery", "استرداد مطالبة"),
    WRITE_OFF("Write-off", "شطب"),
    OTHER("Other", "أخرى");

    private final String labelEn;
    private final String labelAr;

    DocumentTypes(String labelEn, String labelAr) {
        this.labelEn = labelEn;
        this.labelAr = labelAr;
    }

    public String labelEn() {
        return labelEn;
    }

    public String labelAr() {
        return labelAr;
    }

    /**
     * The document type of a journal: its business event type (for a reversal, the reversed journal's), and for bank
     * matches the sign of the party's movement (a credit to the courier accounts is a bank receipt).
     */
    public static DocumentTypes of(String eventType, boolean reversal, long netMinor) {
        if (eventType == null) {
            return OTHER;
        }
        return switch (eventType) {
            case "GoLiveApproved" -> OPENING;
            case "OrderDelivered", "PartialDelivery" -> DELIVERY;
            case "RefusalFeeCollected" -> REFUSAL_FEE;
            case "CashCollected" -> CASH_COLLECTION;
            case "ExchangeDelivered" -> EXCHANGE;
            case "ReturnPickupRefundPaidByCourier" -> RETURN_PICKUP;
            case "RemittanceVerified" -> REMITTANCE;
            case "StatementRevised" -> REMITTANCE_REVISION;
            case "BankLineMatched" -> reversal ? BANK_REVERSAL : netMinor <= 0 ? BANK_RECEIPT : BANK_PAYMENT;
            case "BankMatchReversed" -> BANK_REVERSAL;
            case "ClaimRecovered" -> CLAIM_RECOVERY;
            case "WriteOffApproved" -> WRITE_OFF;
            default -> OTHER;
        };
    }
}
