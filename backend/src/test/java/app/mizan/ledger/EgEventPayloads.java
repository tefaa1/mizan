package app.mizan.ledger;

import app.mizan.banking.BankLineCategorized;
import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankLineMatched;
import app.mizan.banking.BankMatchReversed;
import app.mizan.commerce.CashCollected;
import app.mizan.commerce.DeliveredLine;
import app.mizan.commerce.ExchangeDelivered;
import app.mizan.commerce.OrderDelivered;
import app.mizan.commerce.PartialDelivery;
import app.mizan.commerce.RefusalFeeCollected;
import app.mizan.commerce.ReturnPickupRefundPaidByCourier;
import app.mizan.disputes.ClaimRecovered;
import app.mizan.disputes.RecoveryComponent;
import app.mizan.disputes.RecoveryKind;
import app.mizan.disputes.WriteOffApproved;
import app.mizan.settlement.FeeType;
import app.mizan.settlement.RemittanceVerified;
import app.mizan.settlement.StatementRevised;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One payload per EG event type, built with the producers' own records (commerce, settlement, banking, disputes), so
 * the rules are tested against exactly what the producers submit. Amounts follow the producers' invariants.
 */
public final class EgEventPayloads {

    public static final LocalDate DAY = LocalDate.of(2026, 11, 10);
    public static final UUID SWIFT = UUID.fromString("00000000-0000-0000-0005-000000000101");
    public static final String AWB = "SWF100001";

    /** The payloads of the default provider ({@link #SWIFT}), for unit tests. */
    public static final EgEventPayloads DEFAULT = new EgEventPayloads(SWIFT);

    private final UUID provider;

    /** Payloads whose provider party is {@code provider} (a party row of the test tenant in ITs). */
    public EgEventPayloads(UUID provider) {
        this.provider = provider;
    }

    /** 1,000.00 + 14% VAT; shipping 43.00 + 7.00; cost 600.00; COD 1,190.00 (no deposit). */
    public OrderDelivered orderDelivered(UUID shipment, String awb, long scale) {
        return new OrderDelivered(shipment, awb, UUID.randomUUID(), "ORD-" + awb, provider, DAY, 119_000 * scale,
                List.of(line(100_000 * scale, 14_000 * scale, 60_000 * scale)), 5_000 * scale, 5_000 * scale - 700 * scale,
                700 * scale, "EGP", 0, "EG-VAT-14");
    }

    public OrderDelivered orderDelivered(UUID shipment) {
        return orderDelivered(shipment, AWB, 1);
    }

    public PartialDelivery partialDelivery(UUID shipment, String awb) {
        return new PartialDelivery(shipment, awb, UUID.randomUUID(), "ORD-P", provider, DAY, 57_000,
                List.of(new DeliveredLine(UUID.randomUUID(), "SKU-2", 2, 1, 57_000, 50_000, 7_000, "EG-VAT-14", 30_000)),
                0, 0, 0, "EGP", 0, "EG-VAT-14");
    }

    public RefusalFeeCollected refusalFee(UUID shipment, String awb) {
        return new RefusalFeeCollected(shipment, awb, provider, DAY, 5_700, 5_000, 700, "EGP", "EG-VAT-14",
                UUID.randomUUID());
    }

    public ExchangeDelivered exchange(UUID shipment, String awb) {
        return new ExchangeDelivered(shipment, awb, provider, DAY, 11_400, List.of(line(50_000, 7_000, 30_000)),
                List.of(line(60_000, 8_400, 36_000)), "EGP", UUID.randomUUID(), UUID.randomUUID());
    }

    public ReturnPickupRefundPaidByCourier returnRefund(UUID shipment, String awb) {
        return new ReturnPickupRefundPaidByCourier(shipment, awb, provider, DAY, 57_000,
                List.of(line(50_000, 7_000, 30_000)), "EGP", UUID.randomUUID(), UUID.randomUUID());
    }

    public CashCollected cashCollected(UUID shipment, String awb) {
        return new CashCollected(shipment, awb, UUID.randomUUID(), DAY, 20_000, "EGP", provider);
    }

    /** COD of the given AWBs minus a delivery fee 30.00 + 4.20 VAT per parcel. */
    public RemittanceVerified remittance(String statementKey, List<String> awbs, List<Long> cods,
            List<RemittanceVerified.Adjustment> adjustments) {
        List<RemittanceVerified.Line> lines = new java.util.ArrayList<>();
        long net = 0;
        for (int i = 0; i < awbs.size(); i++) {
            lines.add(new RemittanceVerified.Line(awbs.get(i), null, cods.get(i),
                    List.of(new RemittanceVerified.Fee(FeeType.DELIVERY, 3_000, 420))));
            net += cods.get(i) - 3_420;
        }
        for (RemittanceVerified.Adjustment a : adjustments) {
            net += a.amountMinor();
        }
        return new RemittanceVerified(UUID.randomUUID(), statementKey, provider, "SWIFT", DAY, net, lines, adjustments,
                "EGP");
    }

    public StatementRevised revised(String statementKey, boolean banked, String awb, long codDelta) {
        long net = codDelta;
        return new StatementRevised(UUID.randomUUID(), statementKey, UUID.randomUUID(), banked,
                List.of(new RemittanceVerified.Line(awb, null, codDelta, List.of())), net, provider, "SWIFT", DAY,
                List.of(), "EGP");
    }

    public BankLineMatched bankMatched(UUID matchGroup, UUID ledgerAccountId, String remitKey, long amount,
            long difference) {
        return new BankLineMatched(matchGroup, UUID.randomUUID(), ledgerAccountId, DAY, amount, "EGP",
                List.of(new BankLineMatched.Allocation(remitKey, "REMITTANCE_IN_TRANSIT", amount - difference)),
                difference, difference == 0 ? null : "BANK_CHARGES");
    }

    public BankMatchReversed bankMatchReversed(UUID matchGroup) {
        return new BankMatchReversed(matchGroup);
    }

    public BankLineCategorized bankCharges(UUID ledgerAccountId) {
        return new BankLineCategorized(UUID.randomUUID(), UUID.randomUUID(), ledgerAccountId, DAY, -2_500, "EGP",
                BankLineCategory.BANK_CHARGES, "CHG-1");
    }

    public ClaimRecovered claimRecovered(String receivableKey, String codAwb, String feeAwb) {
        return new ClaimRecovered(UUID.randomUUID(), UUID.randomUUID(), "SWIFT", RecoveryKind.CREDIT_NOTE, DAY,
                receivableKey, List.of(
                new ClaimRecovered.Allocation(UUID.randomUUID(), codAwb, RecoveryComponent.COD, null, 40_000, 0),
                new ClaimRecovered.Allocation(UUID.randomUUID(), feeAwb, RecoveryComponent.FEE, "DELIVERY", 3_420,
                        420, DAY)), "EGP");
    }

    public WriteOffApproved writeOffCod(String awb, long amount) {
        return new WriteOffApproved(UUID.randomUUID(), awb, RecoveryComponent.COD, amount, null, "SWIFT", "EGP");
    }

    public WriteOffApproved writeOffFee(String awb) {
        return new WriteOffApproved(UUID.randomUUID(), awb, RecoveryComponent.FEE, 3_420, "DELIVERY", "SWIFT", "EGP");
    }

    static DeliveredLine line(long net, long vat, long cost) {
        return new DeliveredLine(UUID.randomUUID(), "SKU-1", 2, 2, net + vat, net, vat, "EG-VAT-14", cost);
    }
}
