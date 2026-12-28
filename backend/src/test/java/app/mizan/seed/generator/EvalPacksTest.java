package app.mizan.seed.generator;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.OracleMethod;
import app.mizan.intake.RemittanceLine;
import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.parse.Oracle;
import app.mizan.intake.internal.parse.ParseResult;
import app.mizan.intake.internal.parse.TemplateParser;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.seed.generator.GeneratedWorld.BankStatement;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.LayoutPack.Dates;
import app.mizan.seed.generator.LayoutPack.Layout;
import app.mizan.seed.generator.LayoutPack.Money;
import app.mizan.seed.generator.LayoutPack.Sign;
import app.mizan.seed.generator.LayoutPack.Spec;
import app.mizan.seed.generator.LayoutPack.Totals;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The R3 packs (docs/spec/r3.md 5.8, 6.1, 8.4, 9.2): truths hold, sizes match, locks match what is generated. */
class EvalPacksTest {

    static final List<Layout> LAYOUTS = LayoutPack.layouts();

    // ---------------------------------------------------------------- feature A

    @Test
    void everySolvableLayoutHasATemplateThatReachesItsTruthAndNoUnsolvableOneVerifies() {
        assertThat(LAYOUTS).hasSize(10);
        assertThat(LAYOUTS.stream().filter(l -> l.split().equals(LayoutPack.HELD_OUT))).hasSize(6);
        for (Layout l : LAYOUTS) {
            if (LayoutPack.NOT_A_STATEMENT.equals(l.truth().unsolvable())) {
                continue;
            }
            TemplateDsl dsl = l.id().equals("L01") ? GoldenFiles.manifests().get("nile-xlsx-v2").dsl()
                    : TemplateDslCodec.read(dsl(LayoutPack.SPECS.stream().filter(s -> s.id().equals(l.id()))
                            .findFirst().orElseThrow()));
            ParseResult parsed = TemplateParser.parse(dsl, StatementKind.REMITTANCE, RawFiles.read(l.bytes()),
                    GoldenFiles.context(l.fileName()));
            assertThat(parsed.errors()).as(l.id()).isEmpty();
            Oracle.Result oracle = Oracle.evaluate(StatementKind.REMITTANCE, dsl, parsed, Oracle.BankCredits.NONE,
                    (date, days) -> date.plusDays(days + 4L));
            if (l.truth().unsolvable() != null) {
                assertThat(oracle.method()).as(l.id()).isNotEqualTo(OracleMethod.SUMMARY_TOTALS);
                continue;
            }
            assertThat(oracle.method()).as(l.id() + oracle.report()).isEqualTo(OracleMethod.SUMMARY_TOTALS);
            assertThat(CanonicalLines.sha256(parsed.canonicalLines().stream().map(RemittanceLine.class::cast)
                    .map(x -> canonical(parsed.values().statementRef(), x)).toList())).as(l.id())
                    .isEqualTo(l.truth().canonicalLinesSha256());
        }
    }

    private static String canonical(String ref, RemittanceLine l) {
        String fees = new TreeMap<>(l.fees().entrySet().stream().collect(Collectors.toMap(e -> e.getKey().name(),
                Map.Entry::getValue))).entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(","));
        return String.join("|", ref, l.awb(), l.orderNumber(), l.eventDate().toString(), l.status().name(),
                "" + l.codMinor(), fees, "" + l.vatMinor(), "" + l.netMinor());
    }

    /** The template a careful person would map for a synthetic layout: proves the layout is solvable. */
    private static ObjectNode dsl(Spec s) {
        ObjectNode d = WorldFiles.JSON.createObjectNode();
        d.put("dslVersion", 1).put("format", s.xlsx() ? "XLSX" : "CSV");
        if (s.xlsx()) {
            d.putObject("sheet").put("name", s.sheet());
        } else {
            d.putObject("csv").put("delimiter", s.money() == Money.EUROPEAN ? "SEMICOLON" : "COMMA");
        }
        int header = LayoutPack.headerRow(s);
        d.putObject("header").put("firstRow", header).put("rowCount", s.headerRows());
        d.putObject("data").put("firstRow", header + s.headerRows()).put("end", "LAST_ROW");
        ArrayNode columns = d.putArray("columns");
        List<LayoutPack.Column> cols = LayoutPack.columns(s);
        for (LayoutPack.Column c : cols) {
            if (s.pii().contains(c.field())) {
                continue;
            }
            ArrayNode path = columns.addObject().put("field", c.field()).putArray("header");
            if (s.headerRows() == 2) {
                path.add(c.group());
            }
            path.add(c.label());
        }
        ObjectNode status = d.putObject("valueMaps").putObject("STATUS");
        String[][] words = s.arabic() ? new String[][] {{"تم التسليم", "DELIVERED"},
                {"تسليم جزئي", "PARTIALLY_DELIVERED"}, {"رفض الاستلام", "RETURNED_REFUSED"},
                {"مرتجع - تعذر التسليم", "RETURNED_UNREACHABLE"}, {"استبدال", "EXCHANGE"},
                {"استرجاع", "RETURN_PICKUP"}, {"تحصيل نقدي", "CASH_COLLECTION"}}
                : new String[][] {{"Delivered", "DELIVERED"}, {"Partially Delivered", "PARTIALLY_DELIVERED"},
                        {"Refused", "RETURNED_REFUSED"}, {"Returned - Unreachable", "RETURNED_UNREACHABLE"},
                        {"Exchange", "EXCHANGE"}, {"Return Pickup", "RETURN_PICKUP"},
                        {"Cash Collection", "CASH_COLLECTION"}};
        for (String[] w : words) {
            status.put(w[0], w[1]);
        }
        d.putObject("defaults").put("LINE_TYPE", "PARCEL");
        boolean arabicDigits = s.money() == Money.ARABIC_INDIC || s.money() == Money.EXTENDED;
        d.putObject("numbers").put("digits", "AUTO")
                .put("decimalSeparator", arabicDigits ? "ARABIC" : s.money() == Money.EUROPEAN ? "COMMA" : "DOT")
                .put("thousandsSeparator", arabicDigits ? "ARABIC" : s.money() == Money.EUROPEAN ? "DOT" : "COMMA")
                .put("sign", s.sign() == Sign.LEADING ? "SIGNED" : s.sign() == Sign.TRAILING ? "TRAILING_MINUS"
                        : "PARENTHESES");
        d.put("dates", switch (s.dates()) {
            case TEXT_YMD -> "YMD";
            case SERIAL_1900 -> "EXCEL_SERIAL_1900";
            case SERIAL_1904 -> "EXCEL_SERIAL_1904";
            default -> "DMY";
        });
        d.put("currency", "EGP");
        ArrayNode filters = d.putArray("rowFilters");
        filters.addObject().put("filter", "SKIP_BLANK");
        ObjectNode totals = WorldFiles.JSON.createObjectNode();
        if (s.totals() == Totals.FOOTER) {
            filters.addObject().put("filter", "STOP_AT_LABEL").put("column", "A").putArray("labels")
                    .add(LayoutPack.label(s, "FOOTER"));
            Map<String, String> byField = Map.of("ORDER_NUMBER", "LINE_COUNT", "DELIVERY_FEE", "DELIVERY_FEE_TOTAL",
                    "COD_FEE", "COD_FEE_TOTAL", "RETURN_FEE", "RETURN_FEE_TOTAL", "REFUSAL_FEE", "REFUSAL_FEE_TOTAL",
                    "COD_AMOUNT", "COD_TOTAL", "VAT", "VAT_TOTAL", "NET_AMOUNT", "NET_TOTAL");
            for (int i = 0; i < cols.size(); i++) {
                if (byField.containsKey(cols.get(i).field())) {
                    labeled(totals, byField.get(cols.get(i).field()), null, LayoutPack.label(s, "FOOTER"),
                            String.valueOf((char) ('A' + i)));
                }
            }
        } else {
            String sheet = s.totals() == Totals.SUMMARY_SHEET ? s.arabic() ? "الخلاصة" : "Summary" : null;
            Map.of("COUNT", "LINE_COUNT", "COD", "COD_TOTAL", "FEES", "FEES_TOTAL", "VAT", "VAT_TOTAL", "NET",
                    "NET_TOTAL").forEach((k, t) -> labeled(totals, t, sheet, LayoutPack.label(s, k), "B"));
        }
        ObjectNode statement = d.putObject("statement");
        labeled(statement, "STATEMENT_REF", null, LayoutPack.label(s, "REF"), "B");
        labeled(statement, "PERIOD_START", null, LayoutPack.label(s, "FROM"), "B");
        labeled(statement, "PERIOD_END", null, LayoutPack.label(s, "TO"), "B");
        d.set("totals", totals);
        return d;
    }

    private static void labeled(ObjectNode in, String key, String sheet, String label, String column) {
        ObjectNode n = in.putObject(key).put("source", "LABELED_VALUE");
        if (sheet != null) {
            n.put("sheet", sheet);
        }
        n.put("labelColumn", "A").put("label", label).put("valueColumn", column);
    }

    @Test
    void theHeldOutLayoutsCoverTheVariations() {
        List<Spec> held = LayoutPack.SPECS.stream().filter(s -> s.split().equals(LayoutPack.HELD_OUT)).toList();
        assertThat(held.stream().map(Spec::sign).distinct()).hasSize(3);
        assertThat(held.stream().map(Spec::totals).distinct()).hasSize(3);
        assertThat(held.stream().map(Spec::dates)).contains(Dates.SERIAL_1900, Dates.SERIAL_1904,
                Dates.CELL_D_MMM_YY, Dates.TEXT_DMY);
    }

    // ---------------------------------------------------------------- feature B

    @Test
    void theDecemberStatementContinuesNovemberAndLeavesTheHeroLeftovers() {
        GeneratedWorld w = GeneratorFixtures.get(false).world();
        BankStatement dec = DecemberBank.statement(w);
        assertThat(dec.openingMinor()).isEqualTo(45_142_245L).isEqualTo(w.bank("PCB-EGP").closingMinor());
        assertThat(dec.closingMinor()).isEqualTo(51_135_518L);
        assertThat(dec.lines()).extracting(GeneratedWorld.BankLine::amountMinor)
                .containsExactly(5_869_273L, 125_000L, -1_000L);

        // open in the tour state: Nile's 1-3, 15-17, 18-19 and 26-30 Nov, and ShipHub's last week
        long[] open = List.of("NE-20261101", "NE-20261115", "NE-20261118", "NE-20261126").stream()
                .mapToLong(ref -> w.statement("NILE", ref, 1).netMinor()).toArray();
        long[] all = java.util.Arrays.copyOf(open, 5);
        all[4] = w.statement("SHIPHUB", "SH-20261122", 1).netMinor();
        List<GeneratedWorld.BankLine> nov = w.bank("PCB-EGP").lines();
        assertThat(WorldGenerator.countSubsets(all, dec.lines().get(0).amountMinor(), 100)).isEqualTo(2);
        assertThat(WorldGenerator.countSubsets(all, nov.get(6).amountMinor(), 100)).isEqualTo(2);
        assertThat(WorldGenerator.countSubsets(all, nov.get(8).amountMinor(), 100)).isEqualTo(1);
        assertThat(WorldGenerator.countSubsets(all, 125_000, 100)).isZero();

        TemplateDsl dsl = GoldenFiles.manifests().get("pcb-xlsx").dsl();
        ParseResult parsed = TemplateParser.parse(dsl, StatementKind.BANK, RawFiles.read(StatementWriters.render(dec)),
                GoldenFiles.context(dec.fileName()));
        assertThat(parsed.errors()).isEmpty();
        assertThat(parsed.canonicalLines()).hasSize(3);
        assertThat(Oracle.evaluate(StatementKind.BANK, dsl, parsed, Oracle.BankCredits.NONE,
                (date, days) -> date.plusDays(days)).method()).isEqualTo(OracleMethod.SUMMARY_TOTALS);
    }

    @Test
    void theLeftoverItemsAreSolvableExactlyAsLabelled() {
        List<ObjectNode> held = LeftoverPack.heldOut();
        List<ObjectNode> dev = LeftoverPack.dev();
        assertThat(held).hasSize(80);
        assertThat(dev).hasSize(40);
        List<ObjectNode> all = new ArrayList<>(held);
        all.addAll(dev);
        for (ObjectNode n : all) {
            long amount = n.get("bankLine").get("amountMinor").asLong();
            Map<String, Long> open = new TreeMap<>();
            Map<String, String> refs = new TreeMap<>();
            for (JsonNode i : n.get("openItems")) {
                open.put(i.get("statementKey").asString(), i.get("availableMinor").asLong());
                refs.put(i.get("statementKey").asString(), i.get("statementDate").asString());
            }
            assertThat(open).as(n.get("itemId").asString()).hasSizeGreaterThanOrEqualTo(30)
                    .hasSize(n.get("openItems").size());
            JsonNode keys = n.get("truth").get("settlesStatementKeys");
            if (n.get("truth").get("outcome").asString().equals("UNSOLVABLE")) {
                assertThat(keys).isEmpty();
                continue;
            }
            long sum = 0;
            for (JsonNode k : keys) {
                sum += open.get(k.asString());
                assertThat(LocalDate.parse(refs.get(k.asString())))
                        .isBeforeOrEqualTo(LocalDate.parse(n.get("bankLine").get("valueDate").asString()));
            }
            assertThat(sum).as(n.get("itemId").asString()).isEqualTo(amount);
        }
        assertThat(held.stream().filter(n -> n.get("truth").get("outcome").asString().equals("UNSOLVABLE"))).hasSize(20);
        // no leak between the splits: a misspelled name of the held-out split never occurs in dev
        Set<String> narrations = new HashSet<>();
        held.stream().filter(EvalPacksTest::aliased).forEach(n -> narrations.add(narration(n)));
        assertThat(dev.stream().filter(EvalPacksTest::aliased).map(EvalPacksTest::narration))
                .isNotEmpty().noneMatch(narrations::contains);
    }

    private static boolean aliased(ObjectNode n) {
        return n.get("kind").asString().contains("ALIAS");
    }

    private static String narration(ObjectNode n) {
        return n.get("bankLine").get("narration").asString();
    }

    // ---------------------------------------------------------------- detectors, rush, locks

    @Test
    void theDetectorWorldPlantsTheRequiredCasesAndItsStatementsStillFoot() {
        GeneratedWorld w = DetectorPack.world();
        Map<String, Set<Object>> cases = new TreeMap<>();
        Set<Object> hard = new HashSet<>();
        Set<String> keys = new HashSet<>();
        for (GeneratedWorld.PlantedCase p : w.planted()) {
            if (!p.category().equals("EXCEPTION")) {
                continue;
            }
            assertThat(keys.add((String) p.facts().get("evidenceKey"))).as(p.id()).isTrue();
            if (Boolean.TRUE.equals(p.facts().get("hardClass"))) {
                hard.add(p.facts().get("caseId"));
            } else {
                cases.computeIfAbsent(p.exceptionType(), k -> new HashSet<>()).add(p.id());
            }
        }
        DetectorPack.CASES.forEach((type, n) -> assertThat(cases.get(type)).as(type).hasSizeGreaterThanOrEqualTo(n));
        assertThat(hard).hasSize(16);
        assertThat(w.planted().stream().filter(p -> p.category().equals("NO_EXCEPTION")))
                .hasSizeGreaterThanOrEqualTo(DetectorPack.LEGITIMATE);
        for (ProviderStatement s : w.statements()) {
            if (!s.role().equals("SEED_UPLOAD")) {
                continue;
            }
            GeneratorFixtures.Parsed p = GeneratorFixtures.parse(s.layout(), StatementWriters.render(s));
            assertThat(p.sumNet()).as(s.statementRef()).isEqualTo(p.footer().netMinor()).isEqualTo(s.netMinor());
        }
    }

    @Test
    void theRushPackIsNewDataThatFollowsTheDemoWorld() {
        RushPack rush = GeneratorConfig.rush(GeneratorConfig.RushProfile.TOUR);
        GeneratedWorld demo = GeneratorFixtures.get(false).world();
        assertThat(rush.world().orders()).hasSize(600);
        assertThat(rush.world().webhooks()).hasSizeBetween(2_600, 3_000);
        assertThat(rush.bank().openingMinor()).isEqualTo(32_596_586L);
        Set<String> awbs = demo.shipments().stream().map(GeneratedWorld.Shipment::awb).collect(Collectors.toSet());
        assertThat(rush.world().shipments()).noneMatch(s -> awbs.contains(s.awb()));
        Set<Long> ids = demo.orders().stream().map(GeneratedWorld.Order::id).collect(Collectors.toSet());
        // R2's seed steps use numbers up to #SB10xxx, OR/KP/SM AWBs, and DTB references of their own payment runs
        assertThat(rush.world().orders()).allMatch(o -> o.number() >= 20_001 && !ids.contains(o.id()));
        assertThat(rush.world().webhooks().getLast().occurredAt()).isBefore("2026-12-02T09:00:01Z".transform(
                java.time.Instant::parse));
        assertThat(rush.render().values().stream().map(WorldFiles::sha256).toList()).isEqualTo(
                GeneratorConfig.rush(GeneratorConfig.RushProfile.TOUR).render().values().stream()
                        .map(WorldFiles::sha256).toList());
    }

    /** The committed sets are the generated ones: a generator change that touches a frozen set fails here. */
    @Test
    void theCommittedSetsAndLocksMatchTheGenerator() throws Exception {
        Path eval = evalDir();
        for (Map.Entry<String, byte[]> f : EvalExport.files().entrySet()) {
            assertThat(new String(Files.readAllBytes(eval.resolve(f.getKey())), "UTF-8").replace("\r\n", "\n"))
                    .as(f.getKey()).isEqualTo(new String(f.getValue(), "UTF-8"));
        }
        EvalExport.locks().forEach((set, lock) -> {
            try {
                JsonNode frozen = WorldFiles.JSON.readTree(Files.readAllBytes(eval.resolve(set)
                        .resolve(EvalExport.LOCK)));
                assertThat(frozen.get("items").toString()).as(set).isEqualTo(lock.get("items").toString());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    static Path evalDir() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("eval"))) {
                return p.resolve("eval");
            }
        }
        throw new IllegalStateException("no eval/ folder above " + Path.of("").toAbsolutePath());
    }
}
