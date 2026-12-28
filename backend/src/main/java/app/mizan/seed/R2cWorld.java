package app.mizan.seed;

import app.mizan.seed.generator.Catalog;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * The R2c story as data (docs/spec/r2c.md 9.4-9.6): SA01's Salla orders and wallet cycles, EG01's Kemet Pay card orders
 * and payouts, the Souqly weeks, the bank statements that receive them, ad spend, stock counts and FX rates. Pure and
 * deterministic: no clock, no randomness; every amount is in minor units. The volumes are a representative subset of
 * the spec's (r2-contracts-notes, D-S15).
 */
final class R2cWorld {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 2);
    static final LocalDate CUT_OVER = LocalDate.of(2026, 9, 1);
    static final long NNB_OPENING = 18_500_000L;
    static final String UNALLOCATED_DAY = "2026-11-27";

    /** One generated file. */
    record File(String name, String contentType, byte[] bytes, String party, LocalDate date, String step,
            String description) {
    }

    /** A Salla order; {@code outcome}: DELIVERED, RETURNED, CANCELLED or OPEN. */
    record SallaOrder(int number, LocalDate orderedOn, LocalDate finalOn, String outcome, boolean cod, String carrier,
            String awb, String region, String city, String zone, List<Item> items) {

        long total() {
            return items.stream().mapToLong(i -> i.price * i.qty).sum();
        }

        String id() {
            return "SLA" + (5_500_000L + number);
        }

        String transactionRef() {
            return "SLP-" + number;
        }
    }

    record Item(String sku, String name, int qty, long price) {
    }

    /** A Kemet Pay order. {@code deliveredOn} null: not delivered; {@code cancelledOn} not null: refunded that day. */
    record CardOrder(int number, LocalDate capturedOn, long total, String sku, String provider, LocalDate deliveredOn,
            LocalDate cancelledOn, String transactionRef) {
    }

    record Sku(String sku, String name, long price, long cost) {
    }

    private static final Set<LocalDate> KSA_HOLIDAYS = Set.of(LocalDate.of(2026, 9, 23));
    private static final Map<String, long[]> PLANTED = Map.of("SB-SRM-001", new long[] {12_900, 3_840},
            "SB-SRM-002", new long[] {11_500, 3_310}, "SB-MST-002", new long[] {9_900, 2_980},
            "SB-SUN-001", new long[] {10_900, 3_160});

    final List<Sku> skus = new ArrayList<>();
    final List<SallaOrder> salla = new ArrayList<>();
    final List<CardOrder> cards = new ArrayList<>();
    final List<File> uploads = new ArrayList<>();
    final List<File> samples = new ArrayList<>();

    private final Map<LocalDate, Long> nnbCredits = new TreeMap<>();
    private final Map<LocalDate, String> nnbRefs = new TreeMap<>();
    private final Map<LocalDate, List<Object[]>> alxCredits = new TreeMap<>();

    R2cWorld() {
        skus();
        sallaOrders();
        walletStatements();
        nnbStatements();
        cardOrders();
        kemetPayouts();
        souqly();
        alxStatements();
        adsAndStock();
        uploads.sort(java.util.Comparator.comparing(File::date).thenComparing(File::name));
    }

    // --- calendars and money -------------------------------------------------------------------------------------

    static boolean ksaBusinessDay(LocalDate d) {
        return d.getDayOfWeek() != DayOfWeek.FRIDAY && d.getDayOfWeek() != DayOfWeek.SATURDAY
                && !KSA_HOLIDAYS.contains(d);
    }

    static LocalDate ksaPlus(LocalDate d, int days) {
        LocalDate x = d;
        for (int left = days; left > 0; ) {
            x = x.plusDays(1);
            if (ksaBusinessDay(x)) {
                left--;
            }
        }
        return x;
    }

    static long div(long numerator, long denominator) {
        return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    static long bp(long amount, int bp) {
        return div(amount * bp, 10_000);
    }

    static String money(long minor) {
        return BigDecimal.valueOf(minor, 2).toPlainString();
    }

    static LocalDate d(int month, int day) {
        return LocalDate.of(2026, month, day);
    }

    // --- catalog and orders --------------------------------------------------------------------------------------

    private void skus() {
        int others = 0;
        for (var p : Catalog.load().products()) {
            long[] planted = PLANTED.get(p.sku());
            if (planted != null) {
                skus.add(new Sku(p.sku(), p.nameEn(), planted[0], planted[1]));
            } else if (others < 8) {
                others++;
                skus.add(new Sku(p.sku(), p.nameEn(), div(p.priceMinor(), 348) * 100,
                        div(p.unitCostMinor() * 100, 345)));
            }
        }
    }

    private Item item(String sku, int qty) {
        Sku s = skus.stream().filter(x -> x.sku.equals(sku)).findFirst().orElseThrow();
        return new Item(s.sku, s.name, qty, s.price);
    }

    private static final String[][] PLACES = {{"Riyadh", "Riyadh", "RIYADH"}, {"Makkah", "Jeddah", "WESTERN"},
            {"Riyadh", "Riyadh", "RIYADH"}, {"Eastern Province", "Dammam", "EASTERN"},
            {"Makkah", "Jeddah", "WESTERN"}, {"Riyadh", "Riyadh", "RIYADH"}, {"Asir", "Abha", "OTHER"}};

    /** Two orders per KSA delivery day from 3 Sep to 1 Dec, the two planted ones among them; none ordered on 27 Nov. */
    private void sallaOrders() {
        int i = 0;
        int number = 10_340;
        for (LocalDate day = d(9, 3); !day.isAfter(d(12, 1)); day = day.plusDays(1)) {
            if (!ksaBusinessDay(day)) {
                continue;
            }
            LocalDate ordered = day.minusDays(2);
            if (ordered.toString().equals(UNALLOCATED_DAY)) {
                ordered = ordered.minusDays(1);
            }
            for (int n = 0; n < 2; n++, i++) {
                do {
                    number++;
                } while (number == 10_482 || number == 10_517);
                String outcome = i % 12 == 5 ? "RETURNED" : i % 40 == 17 ? "CANCELLED" : "DELIVERED";
                boolean cod = !outcome.equals("DELIVERED") || i % 5 != 3;
                boolean falcon = i % 5 < 3;
                String[] place = PLACES[i % PLACES.length];
                Sku first = skus.get(i * 5 % skus.size());
                List<Item> items = new ArrayList<>(List.of(item(first.sku, 1 + (i % 7 == 2 ? 1 : 0))));
                if (i % 3 == 0) {
                    items.add(item(skus.get((i * 5 + 3) % skus.size()).sku, 1));
                }
                salla.add(new SallaOrder(number, ordered, day, outcome, cod, falcon ? "FALCON" : "NAJM",
                        (falcon ? "FX6" : "NJ7") + String.format("%08d", 200_000 + number * 7), place[0], place[1],
                        place[2], items));
            }
            if (day.equals(d(11, 24))) {
                salla.add(new SallaOrder(10_482, d(11, 22), day, "DELIVERED", true, "FALCON", "FX600104821",
                        "Riyadh", "Riyadh", "RIYADH", List.of(item("SB-SRM-001", 1), item("SB-MST-002", 1))));
            }
            if (day.equals(d(11, 29))) {
                salla.add(new SallaOrder(10_517, d(11, 26), day, "DELIVERED", true, "NAJM", "NJ700105171",
                        "Makkah", "Jeddah", "WESTERN", List.of(item("SB-SRM-002", 2))));
            }
        }
    }

    static long labelMinor(String zone) {
        return switch (zone) {
            case "RIYADH" -> 2_100;
            case "OTHER" -> 2_900;
            default -> 2_400;
        };
    }

    // --- Salla wallet cycles and NNB -----------------------------------------------------------------------------

    /** type, order, awb, carrier, transaction, fee type, net, vat, payout ref. */
    private record WalletRow(LocalDate on, String type, String order, String awb, String carrier, String tx, String fee,
            long net, long vat, String payoutRef) {
    }

    private void walletStatements() {
        Map<LocalDate, List<WalletRow>> byPayout = new TreeMap<>();
        for (SallaOrder o : salla) {
            if (o.outcome.equals("CANCELLED")) {
                continue;
            }
            LocalDate on = ksaPlus(o.finalOn, 2);
            String order = "#SA-" + o.number;
            List<WalletRow> rows = new ArrayList<>();
            if (o.outcome.equals("DELIVERED") && o.cod) {
                rows.add(new WalletRow(on, "COD credit", order, o.awb, o.carrier, "", "", o.total(), 0, ""));
            }
            if (!o.cod) {
                long fee = bp(o.total(), 220) + 100;
                rows.add(new WalletRow(on, "Payment credit", order, "", "", o.transactionRef(), "", o.total(), 0, ""));
                rows.add(new WalletRow(on, "Fee", order, "", "", o.transactionRef(), "Payment fee", fee,
                        bp(fee, 1500), ""));
            }
            long label = labelMinor(o.zone);
            rows.add(new WalletRow(on, "Fee", order, o.awb, o.carrier, "", "Shipping label", label, bp(label, 1500),
                    ""));
            if (o.outcome.equals("RETURNED")) {
                rows.add(new WalletRow(on, "Fee", order, o.awb, o.carrier, "", "Return label", label, bp(label, 1500),
                        ""));
            } else if (o.cod) {
                rows.add(new WalletRow(on, "Fee", order, o.awb, o.carrier, "", "COD fee", 500, 75, ""));
            }
            byPayout.computeIfAbsent(payoutDay(on), k -> new ArrayList<>()).addAll(rows);
        }
        byPayout.forEach((day, rows) -> {
            if (day.isAfter(TODAY)) {
                return;
            }
            String ref = "SAL-PO-" + day.toString().replace("-", "");
            rows.sort(java.util.Comparator.comparing(WalletRow::on));
            LocalDate from = day.getDayOfWeek() == DayOfWeek.SUNDAY ? day.minusDays(4) : day.minusDays(3);
            List<List<String>> lines = new ArrayList<>();
            long balance = 0;
            for (WalletRow r : rows) {
                balance += r.type.equals("Fee") ? -(r.net + r.vat) : r.net;
                lines.add(List.of(r.on.toString(), r.type, r.order, r.awb, r.carrier, r.tx, r.fee, money(r.net),
                        money(r.vat), r.payoutRef, money(balance)));
            }
            if (balance <= 0) {
                throw new IllegalStateException("The wallet cycle " + ref + " pays nothing out");
            }
            lines.add(List.of(day.toString(), "Payout", "", "", "", "", "", money(balance), "0.00", ref, "0.00"));
            byte[] csv = csv(labels("Statement", ref, "Statement date", day, "Period start", from, "Period end", day,
                    "Opening balance", "0.00", "Closing balance", "0.00"), List.of("date", "type", "order", "awb",
                    "carrier", "transaction", "fee_type", "net", "vat", "payout_ref", "balance"), lines);
            String name = "salla-wallet-" + day + ".csv";
            if (day.equals(TODAY)) {
                samples.add(new File(name, "text/csv", csv, "SALLA", day, "1",
                        "Salla wallet cycle 29 Nov - 1 Dec with payout " + ref));
            } else {
                uploads.add(new File(name, "text/csv", csv, "SALLA", day, null, null));
                LocalDate banked = ksaPlus(day, 1);
                nnbCredits.put(banked, balance);
                nnbRefs.put(banked, ref);
            }
        });
    }

    /** Sunday pays Wednesday to Saturday, Wednesday pays Sunday to Tuesday. */
    private static LocalDate payoutDay(LocalDate creditedOn) {
        LocalDate day = creditedOn.plusDays(1);
        while (day.getDayOfWeek() != DayOfWeek.SUNDAY && day.getDayOfWeek() != DayOfWeek.WEDNESDAY) {
            day = day.plusDays(1);
        }
        return day;
    }

    private void nnbStatements() {
        long balance = NNB_OPENING;
        for (int month = 9; month <= 11; month++) {
            LocalDate from = d(month, 1);
            LocalDate to = from.withDayOfMonth(from.lengthOfMonth());
            long opening = balance;
            List<List<String>> lines = new ArrayList<>();
            for (Map.Entry<LocalDate, Long> e : nnbCredits.entrySet()) {
                if (e.getKey().isBefore(from) || e.getKey().isAfter(to)) {
                    continue;
                }
                balance += e.getValue();
                lines.add(bankLine(e.getKey(), "SALLA PAYOUT " + nnbRefs.get(e.getKey()), nnbRefs.get(e.getKey()),
                        e.getValue(), balance));
            }
            uploads.add(new File("nnb-statement-" + from.toString().substring(0, 7) + ".csv", "text/csv",
                    bankCsv("NNB-SAR", "SAR", from, to, opening, balance, lines), "NNB", to, null, null));
        }
    }

    private static List<String> bankLine(LocalDate on, String description, String reference, long amount,
            long balance) {
        return List.of(on.toString(), on.toString(), description, reference, money(amount), money(balance));
    }

    private static byte[] bankCsv(String account, String currency, LocalDate from, LocalDate to, long opening,
            long closing, List<List<String>> lines) {
        return csv(labels("Account", account, "Currency", currency, "Period start", from, "Period end", to,
                "Opening balance", money(opening), "Closing balance", money(closing)), List.of(account.startsWith("ALX") ? "posting_date" : "booking_date",
                "value_date", "description", "reference", "amount", "balance"), lines);
    }

    // --- Kemet Pay -----------------------------------------------------------------------------------------------

    /** Captures on every day from 2 to 30 Nov except Fridays; the planted orders carry the story's numbers. */
    private void cardOrders() {
        List<app.mizan.seed.generator.GeneratedWorld.Product> products = Catalog.load().products();
        String[] providers = {"SWIFT", "NILE", "SHIPHUB"};
        int number = 9_000;
        int i = 0;
        for (LocalDate day = d(11, 2); !day.isAfter(d(11, 30)); day = day.plusDays(1)) {
            int perDay = day.getDayOfWeek() == DayOfWeek.FRIDAY ? 0 : day.getDayOfMonth() % 3 == 0 ? 1 : 2;
            for (int n = 0; n < perDay; n++, i++) {
                do {
                    number += 1;
                } while (Set.of(9_031, 9_087, 9_104).contains(number));
                var p = products.get((i * 3 + 1) % products.size());
                LocalDate delivered = day.plusDays(2);
                if (delivered.getDayOfWeek() == DayOfWeek.FRIDAY) {
                    delivered = delivered.plusDays(1);
                }
                cards.add(new CardOrder(number, day, p.priceMinor() * (1 + i % 2), p.sku(),
                        providers[i % providers.length], delivered.isAfter(d(12, 1)) ? null : delivered, null,
                        "KP-TX-" + number + "0001"));
            }
            String sku = products.getFirst().sku();
            if (day.equals(d(11, 8))) {
                cards.add(new CardOrder(9_031, day, 89_900, sku, "SWIFT", d(11, 9), null, "KP-TX-90310001"));
            }
            if (day.equals(d(11, 23))) {
                cards.add(new CardOrder(9_087, day, 124_900, sku, null, null, d(11, 24), "KP-TX-90870001"));
            }
            if (day.equals(d(11, 26))) {
                cards.add(new CardOrder(9_104, day, 156_000, sku, "NILE", d(11, 29), null, "KP-TX-91040001"));
            }
        }
    }

    private void kemetPayouts() {
        for (LocalDate from = d(11, 1); from.isBefore(d(11, 23)); from = from.plusDays(7)) {
            LocalDate to = from.plusDays(6);
            LocalDate paid = from.plusDays(9);
            boolean tour = paid.equals(d(12, 1));
            String ref = "KP-PO-" + paid.toString().replace("-", "");
            List<List<String>> lines = new ArrayList<>();
            long net = 0;
            for (CardOrder o : cards) {
                if (o.capturedOn.isBefore(from) || o.capturedOn.isAfter(to)) {
                    continue;
                }
                long fee = o.number == 9_104 ? 6_100 : bp(o.total, 275) + 250;
                long vat = bp(fee, 1400);
                net += o.total - fee - vat;
                lines.add(List.of(o.capturedOn.toString(), "Capture", "#SB" + o.number, o.transactionRef, "", "",
                        money(o.total), money(fee), money(vat), money(o.total - fee - vat)));
                if (o.cancelledOn != null) {
                    net -= o.total;
                    lines.add(List.of(o.cancelledOn.toString(), "Refund", "#SB" + o.number, "KP-RF-90870001",
                            o.transactionRef, "", money(-o.total), "0.00", "0.00", money(-o.total)));
                }
            }
            if (tour) {
                lines.add(List.of("2026-11-26", "Chargeback", "#SB9031", "KP-TX-90310001", "", "CB-2026-0457",
                        "-899.00", "0.00", "0.00", "-899.00"));
                lines.add(List.of("2026-11-26", "Chargeback fee", "#SB9031", "KP-TX-90310001", "", "CB-2026-0457",
                        "0.00", "150.00", "21.00", "-171.00"));
                net -= 107_000;
            }
            byte[] csv = csv(labels("Payout", ref, "Payout date", paid, "Period start", from, "Period end", to,
                    "Net payout", money(net)), List.of("date", "type", "order", "transaction", "parent", "case",
                    "gross", "fee", "fee_vat", "net"), lines);
            File file = new File("kemetpay-payout-" + paid + ".csv", "text/csv", csv, "KEMETPAY", paid,
                    tour ? "3" : null, tour ? "Kemet Pay weekly payout " + ref + " (captures 22-28 Nov)" : null);
            (tour ? samples : uploads).add(file);
            credit(paid.plusDays(1), "KEMET PAY SETTLEMENT " + ref, ref, net);
        }
    }

    private void credit(LocalDate on, String description, String ref, long amount) {
        alxCredits.computeIfAbsent(on, k -> new ArrayList<>()).add(new Object[] {description, ref, amount});
    }

    private void alxStatements() {
        long balance = 0;
        List<List<String>> november = new ArrayList<>();
        List<List<String>> december = new ArrayList<>();
        long closingNovember = 0;
        for (Map.Entry<LocalDate, List<Object[]>> e : alxCredits.entrySet()) {
            if (e.getKey().isAfter(TODAY)) {
                continue;
            }
            for (Object[] c : e.getValue()) {
                balance += (Long) c[2];
                boolean nov = e.getKey().isBefore(d(12, 1));
                (nov ? november : december).add(bankLine(e.getKey(), (String) c[0], (String) c[1], (Long) c[2],
                        balance));
                if (nov) {
                    closingNovember = balance;
                }
            }
        }
        uploads.add(new File("alx-statement-2026-11.csv", "text/csv", bankCsv("ALX-EGP", "EGP", d(11, 2), d(11, 30),
                0, closingNovember, november), "ALX", d(11, 30), null, null));
        samples.add(new File("alx-statement-2026-12-01.csv", "text/csv", bankCsv("ALX-EGP", "EGP", d(12, 1), d(12, 2),
                closingNovember, balance, december), "ALX", d(12, 2), "3",
                "Alexandria Merchant Bank 1-2 Dec with the Kemet Pay credit"));
    }

    // --- Souqly --------------------------------------------------------------------------------------------------

    /** type, order, line, sku, qty, gross, fee type, fee net, fee vat, reference; amount is derived. */
    private record MarketRow(LocalDate on, String type, String order, String line, String sku, String qty, long gross,
            String feeType, long feeNet, long feeVat, String reference) {

        long amount() {
            return switch (type) {
                case "Sale", "Reserve released" -> gross;
                case "Return", "Reserve held", "Carry forward" -> -gross;
                default -> -(feeNet + feeVat);
            };
        }
    }

    private static final long CARRIED = 231_840;
    private long firstReserve;

    private void souqly() {
        for (int week = 0; week < 4; week++) {
            LocalDate from = d(11, 1).plusDays(7L * week);
            String ref = "SQ-" + from.toString().replace("-", "");
            List<MarketRow> rows = new ArrayList<>();
            int sales = new int[] {14, 16, 3, 27}[week];
            List<app.mizan.seed.generator.GeneratedWorld.Product> products = Catalog.load().products();
            for (int i = 0; i < sales; i++) {
                var p = products.get((week * 7 + i) % products.size());
                int qty = 1 + (i % 4 == 1 ? 1 : 0);
                rows.add(new MarketRow(from.plusDays(i % 6), "Sale", "SQO-" + (70_000 + week * 100 + i), "1", p.sku(),
                        String.valueOf(qty), p.priceMinor() * qty, "", 0, 0, ""));
            }
            if (week == 2) {
                for (int i = 0; i < 4; i++) {
                    var p = products.get((7 + i) % products.size());
                    rows.add(new MarketRow(from.plusDays(3), "Return", "SQO-" + (70_100 + i), "1", p.sku(), "1",
                            p.priceMinor(), "", 0, 0, ""));
                }
            }
            if (week == 3) {
                rows.add(new MarketRow(from, "Carry forward", "", "", "", "", CARRIED, "", 0, 0,
                        "SOUQLY:SQ-20261115"));
                rows.add(new MarketRow(from.plusDays(6), "Reserve released", "", "", "", "", firstReserve, "", 0, 0,
                        "SOUQLY:SQ-20261101"));
            }
            Long target = week == 2 ? Long.valueOf(-CARRIED) : week == 3 ? Long.valueOf(690_415) : null;
            List<MarketRow> all = priced(from, rows, target);
            long net = all.stream().mapToLong(MarketRow::amount).sum();
            if (week == 0) {
                firstReserve = all.stream().filter(r -> r.type.equals("Reserve held")).mapToLong(MarketRow::gross)
                        .sum();
            }
            LocalDate statementOn = from.plusDays(9);
            byte[] xlsx = marketplaceXlsx(ref, statementOn, from, from.plusDays(6), net, all);
            String name = "souqly-statement-" + from + ".xlsx";
            String type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            if (week == 3) {
                samples.add(new File(name, type, xlsx, "SOUQLY", statementOn, "4",
                        "Souqly's week 22-28 Nov: the carried deficit clears and the first reserve is released"));
            } else {
                uploads.add(new File(name, type, xlsx, "SOUQLY", statementOn, null, null));
                if (net > 0) {
                    credit(from.plusDays(11), "SOUQLY PAYOUT " + ref, ref, net);
                }
            }
        }
    }

    /** Adds the fees and the reserve; a storage fee (and one sale's price) absorbs the difference to the target. */
    private static List<MarketRow> priced(LocalDate from, List<MarketRow> rows, Long target) {
        for (int bump = 0; bump < 2_000; bump++) {
            List<MarketRow> all = new ArrayList<>();
            long sales = 0;
            long items = 0;
            for (int i = 0; i < rows.size(); i++) {
                MarketRow r = rows.get(i);
                if (i == 0 && target != null) {
                    r = new MarketRow(r.on, r.type, r.order, r.line, r.sku, r.qty, r.gross + bump, "", 0, 0, "");
                }
                all.add(r);
                if (r.type.equals("Sale")) {
                    sales += r.gross;
                    items += Long.parseLong(r.qty);
                    long referral = bp(r.gross, 1000);
                    all.add(new MarketRow(r.on, "Fee", r.order, "1", "", "", 0, "Referral", referral,
                            bp(referral, 1400), ""));
                }
            }
            long fulfilment = items * 1_200;
            LocalDate end = from.plusDays(6);
            all.add(new MarketRow(end, "Fee", "", "", "", "", 0, "Fulfilment", fulfilment, bp(fulfilment, 1400), ""));
            all.add(new MarketRow(end, "Reserve held", "", "", "", "", bp(sales, 500), "", 0, 0, ""));
            if (target == null) {
                return all;
            }
            long excess = all.stream().mapToLong(MarketRow::amount).sum() - target;
            if (excess < 0) {
                throw new IllegalStateException("Souqly week " + from + " is " + excess + " below its target");
            }
            long storage = div(excess * 100, 114);
            if (storage + bp(storage, 1400) == excess) {
                all.add(new MarketRow(end, "Fee", "", "", "", "", 0, "Storage", storage, bp(storage, 1400), ""));
                return all;
            }
        }
        throw new IllegalStateException("No price reaches the Souqly target");
    }

    private static byte[] marketplaceXlsx(String ref, LocalDate statementOn, LocalDate from, LocalDate to, long net,
            List<MarketRow> rows) {
        try (XSSFWorkbook book = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet items = book.createSheet("Items");
            text(items.createRow(0), "date", "type", "order", "line", "sku", "qty", "gross", "fee_type", "fee",
                    "fee_vat", "reference");
            int n = 1;
            for (MarketRow r : rows) {
                text(items.createRow(n++), r.on.toString(), r.type, r.order, r.line, r.sku, r.qty,
                        money(r.type.equals("Carry forward") ? -r.gross : r.gross), r.feeType, money(r.feeNet),
                        money(r.feeVat), r.reference);
            }
            Sheet summary = book.createSheet("Summary");
            text(summary.createRow(0), "Statement", ref);
            text(summary.createRow(1), "Statement date", statementOn.toString());
            text(summary.createRow(2), "Period start", from.toString());
            text(summary.createRow(3), "Period end", to.toString());
            text(summary.createRow(4), "Net payable", money(net));
            book.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void text(Row row, String... values) {
        for (int i = 0; i < values.length; i++) {
            if (!values[i].isEmpty()) {
                row.createCell(i).setCellValue(values[i]);
            }
        }
    }

    // --- ads, stock, FX ------------------------------------------------------------------------------------------

    private void adsAndStock() {
        uploads.add(new File("ads-meta-eg-2026-11.csv", "text/csv", ads("META", "SHOPIFY", 4_125_000, "Winter glow",
                null, 0), "ORBIT-ADS", d(11, 30), null, null));
        uploads.add(new File("ads-tiktok-sa-2026-11.csv", "text/csv", ads("TIKTOK", "SALLA", 987_000, "KSA launch",
                UNALLOCATED_DAY, 41_000), "ORBIT-ADS", d(11, 30), null, null));
        String[][] counts = {{"2026-10-31", "120", "95", "58", "41"}, {"2026-11-21", "85", "64", "40", "22"}};
        for (String[] c : counts) {
            StringBuilder b = new StringBuilder("sku,location,qty_on_hand\n");
            String[] planted = {"SB-SRM-001", "SB-SRM-002", "SB-MST-002", "SB-SUN-001"};
            for (int i = 0; i < 4; i++) {
                b.append(planted[i]).append(",RUH-1,").append(c[i + 1]).append('\n');
            }
            uploads.add(new File("sa01-stock-" + c[0] + ".csv", "text/csv",
                    b.toString().getBytes(StandardCharsets.UTF_8), null, LocalDate.parse(c[0]), null, null));
        }
    }

    private static byte[] ads(String platform, String channel, long total, String campaign, String fixedDay,
            long fixed) {
        StringBuilder b = new StringBuilder("date,platform,campaign,channel,spend\n");
        long left = total - fixed;
        int days = fixedDay == null ? 30 : 29;
        for (int day = 1; day <= 30; day++) {
            LocalDate on = d(11, day);
            long spend;
            if (on.toString().equals(fixedDay)) {
                spend = fixed;
            } else {
                spend = left / days;
                left -= spend;
                days--;
            }
            b.append(on).append(',').append(platform).append(',').append(campaign).append(',').append(channel)
                    .append(',').append(money(spend)).append('\n');
        }
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** SAR to EGP on each Egyptian business day from 1 Sep, ending at 13.0425 on 2 Dec. */
    static Map<LocalDate, BigDecimal> rates() {
        Map<LocalDate, BigDecimal> out = new LinkedHashMap<>();
        for (LocalDate day = CUT_OVER; !day.isAfter(TODAY); day = day.plusDays(1)) {
            if (day.getDayOfWeek() == DayOfWeek.FRIDAY || day.getDayOfWeek() == DayOfWeek.SATURDAY) {
                continue;
            }
            long back = java.time.temporal.ChronoUnit.DAYS.between(day, TODAY);
            out.put(day, new BigDecimal("13.0425").subtract(BigDecimal.valueOf(back * 8 + back % 5, 4)));
        }
        return out;
    }

    // --- files ---------------------------------------------------------------------------------------------------

    private static List<List<String>> labels(Object... kv) {
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.add(List.of(kv[i].toString(), kv[i + 1].toString()));
        }
        return out;
    }

    private static byte[] csv(List<List<String>> labels, List<String> header, List<List<String>> lines) {
        StringBuilder b = new StringBuilder();
        for (List<String> l : labels) {
            b.append(String.join(",", l)).append('\n');
        }
        b.append(String.join(",", header)).append('\n');
        for (List<String> l : lines) {
            b.append(String.join(",", l)).append('\n');
        }
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    static LocalDateTime at(LocalDate day, int hour, int minute) {
        return day.atTime(hour, minute);
    }
}
