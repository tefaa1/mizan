package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.BankStatement;
import app.mizan.seed.generator.GeneratedWorld.Fee;
import app.mizan.seed.generator.GeneratedWorld.PlantedCase;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.Shipment;
import app.mizan.seed.generator.GeneratedWorld.StatementLine;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Predicate;

/**
 * The held-out world of the detector metrics (docs/spec/r3.md 8.4): {@link GeneratorConfig#detectorHeldOut()} with
 * anomalies planted on Nile's and ShipHub's November statements. Every label is one evidence key that must be raised;
 * a case whose wrong line breaks several rules (a full double billing, a delivered parcel billed as a return) carries
 * one label per key, sharing the {@code caseId} fact. The labels follow from what the pack wrote into the files, not
 * from what the detectors find: the hard class is expected to miss.
 */
public final class DetectorPack {

    static final Map<String, Integer> CASES = new LinkedHashMap<>();
    static final int LEGITIMATE = 40;

    static {
        CASES.put("FEE_OVERCHARGE", 40);
        CASES.put("SHORT_COLLECTION", 30);
        CASES.put("STATUS_CONFLICT", 20);
        CASES.put("DUPLICATE_CHARGE", 15);
        CASES.put("WEIGHT_BAND_DISPUTE", 15);
        CASES.put("UNKNOWN_SHIPMENT", 10);
        CASES.put("DELIVERED_NOT_REMITTED", 15);
    }

    private final GeneratedWorld base;
    private final Map<String, Contract> contracts = Contract.loadAll();
    private final SplittableRandom r;
    private final Map<String, Shipment> shipments = new LinkedHashMap<>();
    /** statement ref -> its lines, being edited. */
    private final Map<String, List<StatementLine>> lines = new LinkedHashMap<>();
    private final Map<String, ProviderStatement> statements = new LinkedHashMap<>();
    private final java.util.Set<String> used = new java.util.HashSet<>();
    private final List<PlantedCase> labels = new ArrayList<>();
    private int caseNo;

    private record Pick(ProviderStatement statement, StatementLine line, Shipment shipment) {

        /** {@code NILE:NE-20261101:NE72...}: a parcel on a statement. */
        String key() {
            return statement.statementKey() + ":" + line.awb();
        }

        /** {@code NILE:NE72...}: a parcel of the courier. */
        String parcelKey() {
            return statement.providerCode() + ":" + line.awb();
        }
    }

    private DetectorPack() {
        base = WorldGenerator.generate(GeneratorConfig.detectorHeldOut());
        r = new SplittableRandom(base.config().effectiveSeed() * 1_000_003L + "detectors".hashCode());
        base.shipments().forEach(s -> shipments.put(s.awb(), s));
        for (ProviderStatement s : base.statements()) {
            if (!s.providerCode().equals("SWIFT")) {
                statements.put(s.statementRef(), s);
                lines.put(s.statementRef(), new ArrayList<>(s.lines()));
            }
        }
    }

    /** The world with its planted statements, no bank files, and only this pack's labels. */
    public static GeneratedWorld world() {
        return new DetectorPack().build();
    }

    private GeneratedWorld build() {
        // the anomalies the base world already carries on these statements stay, with their labels
        for (PlantedCase p : base.planted()) {
            if (p.awb() != null && p.statementRef() != null && statements.containsKey(p.statementRef())
                    && !"BANK".equals(p.category())) {
                used.add(p.awb());
                labels.add(p);
            }
        }
        for (int i = 0; i < CASES.get("FEE_OVERCHARGE"); i++) {
            overcharge(i, false);
        }
        for (int i = 0; i < 10; i++) {
            overcharge(i, true);
        }
        for (int i = 0; i < CASES.get("SHORT_COLLECTION"); i++) {
            shortCollection();
        }
        for (int i = 0; i < CASES.get("STATUS_CONFLICT"); i++) {
            if (i < 12) {
                remittedReturn(false);
            } else {
                deliveredBilledAsReturn();
            }
        }
        for (int i = 0; i < 6; i++) {
            if (i < 4) {
                hiddenPartial();
            } else {
                remittedReturn(true);
            }
        }
        for (int i = 0; i < CASES.get("DUPLICATE_CHARGE"); i++) {
            duplicate(i < 10);
        }
        for (int i = 0; i < CASES.get("WEIGHT_BAND_DISPUTE"); i++) {
            weightBand();
        }
        for (int i = 0; i < CASES.get("UNKNOWN_SHIPMENT"); i++) {
            unknown(i);
        }
        for (int i = 0; i < CASES.get("DELIVERED_NOT_REMITTED"); i++) {
            notRemitted();
        }
        legitimate();
        List<ProviderStatement> out = new ArrayList<>();
        for (ProviderStatement s : base.statements()) {
            out.add(statements.containsKey(s.statementRef()) ? rebuilt(s) : s);
        }
        List<BankStatement> banks = base.bankStatements().stream()
                .map(b -> new BankStatement(b.moneyAccountCode(), b.ledgerAccountCode(), b.bankNameEn(),
                        b.bankNameAr(), b.accountNumber(), b.statementRef(), b.format(), b.fileName(), "HISTORY",
                        b.periodStart(), b.periodEnd(), b.openingBalanceDate(), b.openingMinor(), b.closingMinor(),
                        b.lines())).toList();
        return new GeneratedWorld(base.config(), base.products(), base.customers(), base.orders(), base.shipments(),
                base.webhooks(), out, banks, base.goLive(), base.claimResponse(), labels);
    }

    /** Lines re-sorted and re-numbered; Nile's month-end statement uses the known layout so it uploads by itself. */
    private ProviderStatement rebuilt(ProviderStatement s) {
        List<StatementLine> sorted = new ArrayList<>(lines.get(s.statementRef()));
        sorted.sort(Comparator.comparing(StatementLine::eventDate).thenComparing(StatementLine::awb));
        List<StatementLine> numbered = new ArrayList<>();
        for (StatementLine l : sorted) {
            numbered.add(line(l, numbered.size() + 1, l.status(), l.returnReason(), l.weightGrams(), l.codMinor(),
                    l.fees()));
        }
        return new ProviderStatement(s.providerCode(), s.statementRef(), s.revision(),
                s.layout().equals("NILE_XLSX_V2") ? "NILE_XLSX_V1" : s.layout(), s.fileName(), "SEED_UPLOAD",
                s.periodStart(), s.periodEnd(), s.statementDate(), numbered);
    }

    // ---------------------------------------------------------------- the anomalies

    /** Hard: the exposure (VAT included) is 1.01 to 1.50 EGP, around the 1.00 tolerance the audit applies net. */
    private void overcharge(int i, boolean hard) {
        String type = i % 5 < 3 ? "DELIVERY" : i % 5 == 3 ? "COD_COLLECTION" : "RETURN";
        Pick p = pick(x -> x.line.fee(type) > 0 && (type.equals("RETURN") || delivered(x)));
        Contract c = contracts.get(p.line.carrierCode());
        long old = p.line.fee(type);
        long charged;
        do {
            charged = old + (hard ? 89 + r.nextInt(43) : 250 + r.nextInt(4_000));
        } while (bandPrices(c, p.line.zone()).contains(charged)
                || hard && (exposure(c, old, charged) < 101 || exposure(c, old, charged) > 150));
        replace(p, line(p.line, 0, p.line.status(), p.line.returnReason(), p.line.weightGrams(), p.line.codMinor(),
                fees(c, p.line.fees(), type, charged)));
        label("FEE_OVERCHARGE", "FEE_OVERCHARGE:" + p.key() + ":" + type, p, hard, ++caseNo, exposure(c, old, charged));
    }

    private void shortCollection() {
        Pick p = pick(x -> delivered(x) && x.line.codMinor() > 45_000);
        long shortBy = 1_000 + r.nextInt(34) * 1_000L;
        withCod(p, p.line.status(), p.line.returnReason(), p.line.codMinor() - shortBy, p.line.fees());
        label("SHORT_COLLECTION", "SHORT_COLLECTION:" + p.parcelKey(), p, false, ++caseNo, shortBy);
    }

    /**
     * The feed says returned, the statement remits cash: as a delivery, or (hard) as a partial delivery whose amount is
     * plausible for one.
     */
    private void remittedReturn(boolean partial) {
        Pick p = pick(x -> x.shipment.status().equals("RETURNED") && x.line.codMinor() == 0
                && x.shipment.expectedCodMinor() > 0);
        long cod = partial ? partOf(p.shipment.expectedCodMinor()) : p.shipment.expectedCodMinor();
        withCod(p, partial ? "PARTIALLY_DELIVERED" : "DELIVERED", null, cod, p.line.fees());
        label("STATUS_CONFLICT", "STATUS_CONFLICT:" + p.parcelKey(), p, partial, ++caseNo, 0);
    }

    /** The feed says delivered; the statement charges a return and keeps the cash. */
    private void deliveredBilledAsReturn() {
        Pick p = pick(this::delivered);
        Contract c = contracts.get(p.line.carrierCode());
        long cod = p.line.codMinor();
        withCod(p, "RETURNED", "UNREACHABLE", 0, fees(c, p.line.fees(), "RETURN", c.returnFeeMinor()));
        int id = ++caseNo;
        label("STATUS_CONFLICT", "STATUS_CONFLICT:" + p.parcelKey(), p, false, id, 0);
        label("SHORT_COLLECTION", "SHORT_COLLECTION:" + p.parcelKey(), p, false, id, cod);
        label("FEE_OVERCHARGE", "FEE_OVERCHARGE:" + p.key() + ":RETURN", p, false, id,
                exposure(c, 0, c.returnFeeMinor()));
    }

    /** Hard: the feed says delivered in full, the statement claims a partial delivery with a plausible amount. */
    private void hiddenPartial() {
        Pick p = pick(x -> delivered(x) && x.shipment.lines().size() >= 2);
        long cod = p.line.codMinor();
        long part = partOf(cod);
        withCod(p, "PARTIALLY_DELIVERED", null, part, p.line.fees());
        int id = ++caseNo;
        label("STATUS_CONFLICT", "STATUS_CONFLICT:" + p.parcelKey(), p, true, id, 0);
        label("SHORT_COLLECTION", "SHORT_COLLECTION:" + p.parcelKey(), p, true, id, cod - part);
    }

    private long partOf(long cod) {
        return cod * (45 + r.nextInt(35)) / 100 / 100 * 100;
    }

    /** The parcel billed again on the courier's next statement: the delivery fee of a return, or the whole line. */
    private void duplicate(boolean feeOnly) {
        Pick p = pick(x -> next(x.statement) != null && (feeOnly
                ? x.shipment.status().equals("RETURNED") && x.line.codMinor() == 0 : delivered(x)));
        ProviderStatement later = next(p.statement);
        StatementLine again = feeOnly
                ? line(p.line, 0, p.line.status(), p.line.returnReason(), p.line.weightGrams(), 0,
                        p.line.fees().stream().filter(f -> f.type().equals("DELIVERY")).toList()) : p.line;
        lines.get(later.statementRef()).add(new StatementLine(0, again.awb(), again.orderRef(), again.carrierCode(),
                again.kind(), again.status(), again.returnReason(), later.periodStart(), again.zone(),
                again.weightGrams(), again.codMinor(), again.fees(), "DETECTOR"));
        int id = ++caseNo;
        Pick second = new Pick(later, again, p.shipment);
        for (Fee f : again.fees()) {
            if (f.netMinor() > 0) {
                label("DUPLICATE_CHARGE", "DUPLICATE_CHARGE:" + second.key() + ":" + f.type(), second, false, id,
                        f.netMinor() + f.vatMinor());
            }
        }
        if (again.codMinor() > 0) {
            label("DUPLICATE_CHARGE", "DUPLICATE_CHARGE:" + second.key() + ":COD", second, false, id, 0);
        }
    }

    private void weightBand() {
        Pick p = pick(x -> delivered(x) && x.shipment.declaredWeightGrams() <= 2_000);
        Contract c = contracts.get(p.line.carrierCode());
        int band = p.shipment.declaredWeightGrams() <= 1_000 ? 1 : 2;
        int billed = band * 1_000 + 100 + r.nextInt(8) * 100;
        long charged = c.deliveryFee(p.line.zone(), billed);
        replace(p, line(p.line, 0, p.line.status(), p.line.returnReason(), billed, p.line.codMinor(),
                fees(c, p.line.fees(), "DELIVERY", charged)));
        label("WEIGHT_BAND_DISPUTE", "WEIGHT_BAND_DISPUTE:" + p.key(), p, false, ++caseNo,
                exposure(c, p.line.fee("DELIVERY"), charged));
    }

    /** A line for a parcel the merchant never shipped. */
    private void unknown(int i) {
        Pick like = pick(this::delivered);
        String awb = like.line.awb().substring(0, 2) + (like.line.carrierCode().equals("NILE") ? "7999" : "9997")
                + String.format("%05d", 10_000 + i * 137);
        StatementLine l = like.line;
        lines.get(like.statement.statementRef()).add(new StatementLine(0, awb, "SB" + (99_001 + i), l.carrierCode(),
                l.kind(), l.status(), null, l.eventDate(), l.zone(), l.weightGrams(), l.codMinor(), l.fees(),
                "DETECTOR"));
        label("UNKNOWN_SHIPMENT", "UNKNOWN_SHIPMENT:" + like.statement.statementKey() + ":" + awb,
                new Pick(like.statement, l, null), false, ++caseNo, l.feesNetMinor() + l.vatMinor(), awb);
    }

    /** Delivered long before the business date and on no statement. */
    private void notRemitted() {
        Pick p = pick(x -> {
            Contract c = contracts.get(x.statement.providerCode());
            return delivered(x) && EgCalendar.INSTANCE.businessDaysBetween(x.shipment.finalOn(),
                    GeneratorConfig.BUSINESS_DATE) > c.expectedLagBd() + c.graceBd();
        });
        lines.get(p.statement.statementRef()).remove(p.line);
        label("DELIVERED_NOT_REMITTED", "DELIVERED_NOT_REMITTED:" + p.parcelKey(), p, false, ++caseNo,
                p.line.codMinor());
    }

    /** Forty untouched legitimate variants that must raise nothing. */
    private void legitimate() {
        int have = (int) labels.stream().filter(x -> x.category().equals("NO_EXCEPTION")).count();
        for (int i = have; i < LEGITIMATE; i++) {
            int kind = i % 3;
            Pick p = pick(x -> switch (kind) {
                case 0 -> delivered(x) && !x.shipment.codChanges().isEmpty();
                case 1 -> x.shipment.status().equals("PARTIALLY_DELIVERED");
                default -> x.shipment.refusalFeeMinor() > 0;
            });
            labels.add(new PlantedCase("LEGIT_" + (i + 1), "NO_EXCEPTION", null, p.statement.providerCode(),
                    p.line.awb(), p.statement.statementRef(), p.statement.fileName(), PlantedCases.facts("variant",
                    kind == 0 ? "COD_EDIT_BEFORE_OFD" : kind == 1 ? "PARTIAL_DELIVERY" : "REFUSAL_FEE")));
        }
    }

    // ---------------------------------------------------------------- helpers

    private boolean delivered(Pick p) {
        return p.shipment.status().equals("DELIVERED") && p.line.codMinor() > 0;
    }

    /** A background forward parcel no other case uses. */
    private Pick pick(Predicate<Pick> suits) {
        List<Pick> all = new ArrayList<>();
        for (Map.Entry<String, List<StatementLine>> e : lines.entrySet()) {
            for (StatementLine l : e.getValue()) {
                Shipment s = shipments.get(l.awb());
                if (used.contains(l.awb()) || s == null || !s.kind().equals("FORWARD") || s.referenceOnly()
                        || s.relatedAwb() != null || l.plantedRole() != null) {
                    continue;
                }
                Pick p = new Pick(statements.get(e.getKey()), l, s);
                if (suits.test(p)) {
                    all.add(p);
                }
            }
        }
        if (all.isEmpty()) {
            throw new IllegalStateException("the detector world has no parcel left for case " + (caseNo + 1));
        }
        Pick p = all.get(r.nextInt(all.size()));
        used.add(p.line.awb());
        return p;
    }

    private ProviderStatement next(ProviderStatement s) {
        return statements.values().stream().filter(x -> x.providerCode().equals(s.providerCode())
                && x.periodStart().isAfter(s.periodEnd())).min(Comparator.comparing(ProviderStatement::periodStart))
                .orElse(null);
    }

    private void withCod(Pick p, String status, String reason, long cod, List<Fee> fees) {
        Contract c = contracts.get(p.line.carrierCode());
        replace(p, line(p.line, 0, status, reason, p.line.weightGrams(), cod,
                fees(c, fees, "COD_COLLECTION", c.codFee(cod))));
    }

    private void replace(Pick p, StatementLine by) {
        List<StatementLine> all = lines.get(p.statement.statementRef());
        all.set(all.indexOf(p.line), by);
    }

    private static StatementLine line(StatementLine l, int no, String status, String reason, int grams, long cod,
                                      List<Fee> fees) {
        return new StatementLine(no, l.awb(), l.orderRef(), l.carrierCode(), l.kind(), status, reason, l.eventDate(),
                l.zone(), grams, cod, fees, l.plantedRole());
    }

    private static List<Fee> fees(Contract c, List<Fee> old, String type, long net) {
        List<Fee> out = new ArrayList<>(old.stream().filter(f -> !f.type().equals(type)).toList());
        if (net != 0) {
            out.add(new Fee(type, net, c.vat(net)));
        }
        out.sort(Comparator.comparingInt(f -> FeeEngine.FEE_ORDER.indexOf(f.type())));
        return out;
    }

    private static long exposure(Contract c, long expected, long charged) {
        return charged - expected + c.vat(charged) - c.vat(expected);
    }

    private static List<Long> bandPrices(Contract c, String zone) {
        return List.of(c.deliveryFee(zone, 1_000), c.deliveryFee(zone, 2_000), c.deliveryFee(zone, 3_000));
    }

    private void label(String type, String key, Pick p, boolean hard, int id, long exposure) {
        label(type, key, p, hard, id, exposure, p.line.awb());
    }

    private void label(String type, String key, Pick p, boolean hard, int id, long exposure, String awb) {
        labels.add(new PlantedCase("DET_" + String.format("%03d", id) + "_" + type
                + (type.equals("DUPLICATE_CHARGE") ? key.substring(key.lastIndexOf(':')).replace(':', '_') : ""),
                "EXCEPTION", type, p.statement.providerCode(), awb, p.statement.statementRef(),
                p.statement.fileName(), PlantedCases.facts("caseId", id, "evidenceKey", key, "exposureMinor", exposure,
                "hardClass", hard)));
    }
}
