package app.mizan.seed.generator;

import app.mizan.seed.generator.Drafts.ShipmentDraft;
import app.mizan.seed.generator.GeneratedWorld.Fee;
import app.mizan.seed.generator.GeneratedWorld.StatementLine;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Prices a shipment's final event under its carrier's contract (docs/spec/generator.md section 4.2). The same rules
 * are what the settlement lane's fee audit should reproduce; only planted lines deviate from them.
 */
final class FeeEngine {

    static final List<String> FEE_ORDER =
            List.of("DELIVERY", "COD_COLLECTION", "RETURN", "REFUSAL", "WEIGHT_SURCHARGE", "OTHER");

    private final Map<String, Contract> contracts;

    FeeEngine(Map<String, Contract> contracts) {
        this.contracts = contracts;
    }

    Contract contract(String code) {
        return contracts.get(code);
    }

    /** The COD column of the statement line: collected cash; a refused parcel's customer refusal fee; minus a refund. */
    static long statementCod(ShipmentDraft s) {
        if (s.kind.equals("FORWARD") && s.status.equals("RETURNED")) {
            return s.refusalFeeMinor;
        }
        return s.collectedMinor;
    }

    /** Contract fees (net of VAT) by fee type, in {@link #FEE_ORDER}; zero fees omitted. */
    Map<String, Long> expectedNet(ShipmentDraft s) {
        Contract c = contracts.get(s.carrierCode);
        long cod = statementCod(s);
        Map<String, Long> net = new LinkedHashMap<>();
        switch (s.kind) {
            case "FORWARD" -> {
                net.put("DELIVERY", c.deliveryFee(s.zone, s.weightGrams));
                switch (s.status) {
                    case "DELIVERED" -> net.put("COD_COLLECTION", c.codFee(cod));
                    case "PARTIALLY_DELIVERED" -> {
                        net.put("COD_COLLECTION", c.codFee(cod));
                        net.put("RETURN", c.returnFeeMinor());
                    }
                    case "RETURNED" -> {
                        if ("REFUSED".equals(s.returnReason)) {
                            net.put("REFUSAL", c.refusalMerchantMinor());
                        } else {
                            net.put("RETURN", c.returnFeeMinor());
                        }
                        net.put("COD_COLLECTION", c.codFee(cod));
                    }
                    default -> throw new IllegalStateException("unpriced status " + s.status);
                }
            }
            case "EXCHANGE" -> {
                net.put("DELIVERY", c.deliveryFee(s.zone, s.weightGrams));
                net.put("COD_COLLECTION", c.codFee(cod));
                net.put("RETURN", c.returnFeeMinor());
            }
            case "RETURN_PICKUP" -> net.put("RETURN", c.returnFeeMinor());
            case "CASH_COLLECTION" -> {
                net.put("DELIVERY", c.deliveryFee(s.zone, s.weightGrams));
                net.put("COD_COLLECTION", c.codFee(cod));
            }
            default -> throw new IllegalStateException("unknown kind " + s.kind);
        }
        if (s.providerCode.equals("SHIPHUB")) {
            net.put("OTHER", contracts.get("SHIPHUB").aggregatorFeeMinor());
        }
        return ordered(net);
    }

    /** What the provider charges: the contract fees with the shipment's planted overrides applied. */
    Map<String, Long> chargedNet(ShipmentDraft s) {
        Map<String, Long> net = new LinkedHashMap<>(expectedNet(s));
        net.putAll(s.feeOverrides);
        return ordered(net);
    }

    /** Fees with VAT (each fee's VAT rounded HALF_UP on its own). */
    List<Fee> withVat(Map<String, Long> net) {
        long vatBp = contracts.get("SWIFT").vatRateBp();
        List<Fee> fees = new ArrayList<>();
        for (Map.Entry<String, Long> e : net.entrySet()) {
            fees.add(new Fee(e.getKey(), e.getValue(), Amounts.bp(e.getValue(), vatBp)));
        }
        return fees;
    }

    /** The statement line the provider prints for a shipment (planted overrides applied). */
    StatementLine line(ShipmentDraft s, int lineNo) {
        return new StatementLine(lineNo, s.awb, s.order.number == 0 ? null : "SB" + s.order.number, s.carrierCode,
                s.kind, s.status, s.returnReason, s.finalOn(), s.zone, s.weightGrams, statementCod(s),
                withVat(chargedNet(s)), s.plantedRole);
    }

    /** Net of the provider's line for a shipment (COD minus charged fees and their VAT). */
    long lineNet(ShipmentDraft s) {
        long net = statementCod(s);
        for (Fee f : withVat(chargedNet(s))) {
            net -= f.netMinor() + f.vatMinor();
        }
        return net;
    }

    private static Map<String, Long> ordered(Map<String, Long> net) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String type : FEE_ORDER) {
            Long v = net.get(type);
            if (v != null && v != 0) {
                out.put(type, v);
            }
        }
        return out;
    }
}
