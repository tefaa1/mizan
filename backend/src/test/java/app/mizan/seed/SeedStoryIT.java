package app.mizan.seed;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.seed.generator.GeneratedWorld;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The SEED tenant "going live today" (SPEC 6.1-6.3) as the seed builder leaves it: built once through the real services
 * by the application's startup, frozen, and checked here against the generator's ground truth ({@code labels.json}).
 * Writes {@code target/artifacts/invariants-seed.json} and {@code target/artifacts/seed-story.json}.
 */
@SeedTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SeedStoryIT {

    static final String SEED = SeedIds.TENANT.toString();
    static final String MONTH_END = SeedIds.MONTH_END_TENANT.toString();
    /** The Egyptian entity (R1's story); the KSA entity of R2c is checked on its own. */
    static final String EG = "entity_id = '" + SeedIds.EG01 + "'";

    @Autowired
    SeedBuilder builder;

    @Autowired
    SeedWorld world;

    @Autowired
    JsonMapper json;

    final JdbcClient owner = SeedTestcontainers.owner();
    final ObjectNode story = JsonMapper.builder().build().createObjectNode();

    @BeforeAll
    void writeArtifacts() throws IOException {
        Path dir = Path.of("target", "artifacts");
        Files.createDirectories(dir);
        ObjectNode report = json.createObjectNode();
        report.put("generated", OffsetDateTime.now(ZoneOffset.UTC).toString());
        report.put("javaVersion", System.getProperty("java.version"));
        report.put("osName", System.getProperty("os.name"));
        report.put("availableProcessors", Runtime.getRuntime().availableProcessors());
        report.put("tenant", SEED);
        report.put("seedVersion", SeedBuilder.VERSION);
        ArrayNode checks = report.putArray("checks");
        for (Map<String, Object> check : builder.invariants()) {
            ObjectNode c = checks.addObject();
            c.put("checkId", (String) check.get("checkId"));
            c.put("description", (String) check.get("description"));
            Object v = check.get("violations");
            if (v == null) {
                c.putNull("violations");
            } else {
                c.put("violations", ((Number) v).longValue());
            }
        }
        Files.writeString(dir.resolve("invariants-seed.json"), json.writerWithDefaultPrettyPrinter()
                .writeValueAsString(report));

        story.set("statusCounts", json.valueToTree(counts("""
                select 'order:' || case when reference_only then 'REF:' else 'NOV:' end || status as k, count(*)
                from commerce.v_order where tenant_id = cast(:t as uuid) group by 1
                union all
                select 'shipment:' || case when reference_only then 'REF:' else 'NOV:' end || kind || ':' || status,
                       count(*)
                from commerce.v_shipment where tenant_id = cast(:t as uuid) group by 1
                union all
                select 'statement:' || kind || ':' || state, count(*)
                from intake.v_statement where tenant_id = cast(:t as uuid) group by 1
                union all
                select 'openitem:' || account_code || ':' || key_prefix || ':' || case when closed_on is null
                       then 'OPEN' else 'CLOSED' end, count(*)
                from ledger.v_open_item where tenant_id = cast(:t as uuid) group by 1
                union all
                select 'exception:' || type || ':' || state, count(*)
                from disputes.v_exception where tenant_id = cast(:t as uuid) group by 1
                union all
                select 'match:' || state || ':' || coalesce(strategy, '-'), count(*)
                from banking.v_match_group where tenant_id = cast(:t as uuid) group by 1
                union all
                select 'event:' || event_type || ':' || status, count(*)
                from ledger.v_business_event where tenant_id = cast(:t as uuid) group by 1
                """)));
        story.set("openItemBalances", json.valueToTree(counts("""
                select account_code || ':' || key_prefix, sum(balance_minor)
                from ledger.v_open_item where tenant_id = cast(:t as uuid) and closed_on is null group by 1
                """)));
        story.set("exceptions", json.valueToTree(owner.sql("""
                        select type, state, evidence_key, exposure_minor, trigger_date::text, deadline_date::text
                        from disputes.v_exception where tenant_id = cast(:t as uuid) order by evidence_key
                        """).param("t", SEED).query().listOfRows()));
        story.set("build", json.valueToTree(owner.sql("""
                        select state, version, build_ms, fingerprint::text as fingerprint
                        from seed.template_build where tenant_id = cast(:t as uuid)
                        """).param("t", SEED).query().singleRow()));
        Files.writeString(dir.resolve("seed-story.json"), json.writerWithDefaultPrettyPrinter()
                .writeValueAsString(story));
    }

    Map<String, Long> counts(String sql) {
        Map<String, Long> out = new TreeMap<>();
        owner.sql(sql).param("t", SEED).query((rs, n) -> out.put(rs.getString(1), rs.getLong(2))).list();
        return out;
    }

    long count(String sql) {
        return owner.sql(sql).param("t", SEED).query(Long.class).single();
    }

    @Test
    void theTemplateIsFrozenReadyWithZeroInvariantViolations() {
        assertThat(builder.isReady()).isTrue();
        assertThat(owner.sql("select state from seed.template_build where tenant_id = cast(:t as uuid)")
                .param("t", SEED).query(String.class).single()).isEqualTo("READY");
        List<Map<String, Object>> invariants = builder.invariants();
        assertThat(invariants).isNotEmpty();
        assertThat(invariants).allSatisfy(c -> assertThat(c.get("violations")).as(c.toString()).isEqualTo(0L));
        assertThat(owner.sql("select as_of_date from tenant where id = cast(:t as uuid)").param("t", SEED)
                .query(LocalDate.class).single()).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(count("""
                select count(*) from ledger.v_business_event where tenant_id = cast(:t as uuid) and status <> 'POSTED'
                """)).isZero();
        assertThat(count("""
                select count(*) from work_item where tenant_id = cast(:t as uuid) and status <> 'DONE'
                """)).isZero();
        assertThat(count("""
                select count(*) from ledger.v_journal where tenant_id = cast(:t as uuid) and number is null
                """)).isZero();
    }

    @Test
    void goLiveStaysImportedWithTheOpeningPeriodOpen() {
        assertThat(owner.sql("select go_live_state from legal_entity where id = :e").param("e", SeedIds.EG01)
                .query(String.class).single()).isEqualTo("IMPORTED");
        Map<String, Long> golive = counts("""
                select kind || ':' || state, count(*) from intake.v_statement
                where tenant_id = cast(:t as uuid) and kind in ('OPENING_TB', 'OPENING_ITEMS') and %s group by 1
                """.formatted(EG));
        assertThat(golive).containsEntry("OPENING_TB:PUBLISHED", 1L).containsEntry("OPENING_ITEMS:PUBLISHED", 3L);
        Map<String, Long> periods = counts("""
                select coalesce(code, kind) || ':' || status, count(*) from ledger.v_fiscal_period
                where tenant_id = cast(:t as uuid) and %s group by 1
                """.formatted(EG));
        assertThat(periods).containsKeys("OPENING:OPEN", "2026-11:OPEN", "2026-12:OPEN");
    }

    @Test
    void ordersAndShipmentsComeFromTheStoreAndTheCourierFeed() {
        GeneratedWorld w = world.world();
        long novemberOrders = w.orders().stream().filter(o -> o.orderedAt().toLocalDate()
                .isAfter(LocalDate.of(2026, 10, 31))).count();
        assertThat(count("""
                select count(*) from commerce.v_order where tenant_id = cast(:t as uuid) and not reference_only
                  and order_number = any(cast('{%s}' as text[]))
                """.formatted(w.orders().stream().filter(o -> o.orderedAt().toLocalDate()
                        .isAfter(LocalDate.of(2026, 10, 31))).map(GeneratedWorld.Order::reference)
                .collect(Collectors.joining(","))))).isEqualTo(novemberOrders);
        assertThat(count("""
                select count(*) from commerce.v_order where tenant_id = cast(:t as uuid) and reference_only
                """)).isEqualTo(world.backfill().size());
        Map<String, Long> expectedKinds = w.shipments().stream().filter(s -> !s.referenceOnly())
                .collect(Collectors.groupingBy(GeneratedWorld.Shipment::kind, TreeMap::new, Collectors.counting()));
        Map<String, Long> kinds = counts("""
                select kind, count(*) from commerce.v_shipment where tenant_id = cast(:t as uuid) and not reference_only
                  and awb = any(cast('{%s}' as text[]))
                group by 1
                """.formatted(w.shipments().stream().map(GeneratedWorld.Shipment::awb).collect(Collectors.joining(","))));
        assertThat(kinds).isEqualTo(expectedKinds);
        // no parcel is in transit at the business date (generator.md 6)
        assertThat(count("""
                select count(*) from commerce.v_shipment where tenant_id = cast(:t as uuid)
                  and status not in ('DELIVERED', 'PARTIALLY_DELIVERED', 'RETURNED', 'CANCELLED', 'LOST')
                """)).isZero();
        assertThat(count("""
                select count(*) from webhook_inbox where tenant_id = cast(:t as uuid) and status <> 'PROCESSED'
                """)).isZero();
        assertThat(count("select count(*) from webhook_inbox where tenant_id = cast(:t as uuid)"))
                .as("R1's deliveries and R2's own riders, refund and KSA orders").isGreaterThan(w.webhooks().size());
    }

    @Test
    void thePreTourStatementsArePostedAndDtbIsMatched() {
        Map<String, Long> statements = counts("""
                select kind || ':' || coalesce((select code from party p where p.id = s.counterparty_party_id), '-'),
                       count(*)
                from intake.v_statement s where tenant_id = cast(:t as uuid) and kind in ('REMITTANCE', 'BANK')
                  and %s group by 1
                """.formatted(EG));
        assertThat(statements).containsExactlyInAnyOrderEntriesOf(Map.of("REMITTANCE:NILE", 7L,
                "REMITTANCE:SHIPHUB", 4L, "BANK:DTB", 1L, "REMITTANCE:OWN-RIDERS", 1L, "BANK:ALX", 1L));
        assertThat(count("""
                select count(*) from intake.v_statement where tenant_id = cast(:t as uuid) and kind = 'REMITTANCE'
                  and state not in ('POSTED', 'BANKED')
                """)).isZero();
        // ShipHub W1-W3 were paid into DTB in November (W4 on 1 Dec, outside the MT940)
        assertThat(count("""
                select count(*) from intake.v_statement where tenant_id = cast(:t as uuid) and kind = 'REMITTANCE'
                  and state = 'BANKED'
                """)).isEqualTo(3);
        assertThat(count("""
                select count(*) from intake.v_import_file where tenant_id = cast(:t as uuid) and state = 'REJECTED'
                """)).isZero();
        // the tour's statements are not in yet
        assertThat(count("""
                select count(*) from intake.v_statement s join party p on p.id = s.counterparty_party_id
                where s.tenant_id = cast(:t as uuid) and p.code in ('SWIFT', 'PCB') and s.kind in ('REMITTANCE', 'BANK')
                """)).isZero();
    }

    @Test
    void openItemsSitOnTheControlAccountsTheStoryExpects() {
        Map<String, Long> open = counts("""
                select account_code || ':' || key_prefix, count(*) from ledger.v_open_item
                where tenant_id = cast(:t as uuid) and closed_on is null and %s group by 1
                """.formatted(EG));
        // no OVERPAY, SUSPENSE or provider payable leftovers: every remittance found its parcels
        assertThat(open.keySet()).containsExactlyInAnyOrder("1150:XFER", "1200:SHIPMENT", "1210:REMIT", "1410:FEEINV",
                // R2a: the released run in transit, two unpaid bills, Youssef's advance and November's payroll
                "2050:PAY", "2110:BILL", "1250:ADV", "2430:PAYROLL", "2440:SI", "2450:SALTAX",
                // R2c: card captures in clearing, the marketplace reserve and its payable, a customer deposit
                "1230:PSPTX", "1270:RESERVE", "2100:PROVIDER_AP", "2310:DEPOSIT");
        // remittances in transit: Nile's seven statements (paid into PCB, imported in tour step 8) and ShipHub's W4
        Set<String> banked = Set.of("SH-20261101", "SH-20261108", "SH-20261115");
        long expectedRemit = 0;
        long expectedRemitCount = 0;
        for (JsonNode s : world.labels().path("statements")) {
            if ("SEED_UPLOAD".equals(s.path("role").asString()) && !banked.contains(s.path("statementRef").asString())) {
                expectedRemit += s.path("netMinor").asLong();
                expectedRemitCount++;
            }
        }
        assertThat(expectedRemitCount).isEqualTo(8);
        assertThat(open).containsEntry("1210:REMIT", expectedRemitCount);
        assertThat(owner.sql("""
                        select coalesce(sum(balance_minor), 0) from ledger.v_open_item
                        where tenant_id = cast(:t as uuid) and closed_on is null and account_code = '1210'
                        """).param("t", SEED).query(Long.class).single()).isEqualTo(expectedRemit);
        // the PCB -> DTB transfer of 12 Nov: DTB's side is in, PCB's arrives with tour step 8
        assertThat(owner.sql("""
                        select balance_minor from ledger.v_open_item
                        where tenant_id = cast(:t as uuid) and closed_on is null and account_code = '1150'
                        """).param("t", SEED).query(Long.class).single()).isEqualTo(-15_000_000L);
        // every open Cash-at-courier item is a November parcel delivered and not yet remitted
        assertThat(count("""
                select count(*) from ledger.v_open_item o
                where o.tenant_id = cast(:t as uuid) and o.closed_on is null and o.account_code = '1200'
                  and not exists (select 1 from commerce.v_shipment s where s.tenant_id = o.tenant_id
                                  and s.open_item_key = o.item_key and not s.reference_only)
                """)).isZero();
        assertThat(count("""
                select count(*) from banking.v_match_group g join banking.money_account m on m.id = g.money_account_id
                where g.tenant_id = cast(:t as uuid) and g.state = 'APPROVED' and m.code = 'DTB-EGP'
                """)).isEqualTo(3);
    }

    @Test
    void thePlantedCasesOfThePrePostedStatementsAreFlaggedExactly() {
        JsonNode labels = world.labels();
        Set<String> prePosted = world.world().statements().stream().filter(s -> "SEED_UPLOAD".equals(s.role()))
                .map(GeneratedWorld.ProviderStatement::statementRef).collect(Collectors.toSet());
        Map<String, String> expected = new TreeMap<>();
        Set<String> legitimateAwbs = new java.util.TreeSet<>();
        for (JsonNode c : labels.path("plantedCases")) {
            String ref = c.path("statementRef").asString("");
            if (!prePosted.contains(ref)) {
                continue;
            }
            if ("EXCEPTION".equals(c.path("category").asString())) {
                expected.put(c.path("facts").path("evidenceKey").asString(), c.path("exceptionType").asString());
            } else if ("NO_EXCEPTION".equals(c.path("category").asString())) {
                legitimateAwbs.add(c.path("awb").asString());
            }
        }
        assertThat(expected).as("labels.json has the expiring Nile overcharge").hasSize(1);
        assertThat(legitimateAwbs).isNotEmpty();
        Map<String, String> raised = new TreeMap<>();
        owner.sql("""
                        select evidence_key, type from disputes.v_exception
                        where tenant_id = cast(:t as uuid) and exposure_minor > 0
                        """).param("t", SEED)
                .query((rs, n) -> raised.put(rs.getString(1), rs.getString(2))).list();
        assertThat(raised).isEqualTo(expected);
        assertThat(count("""
                select count(*) from disputes.v_exception where tenant_id = cast(:t as uuid)
                  and awb = any(cast(:awbs as text[]))
                """.replace(":awbs", "'{" + String.join(",", legitimateAwbs) + "}'"))).isZero();
    }

    @Test
    void theExpiringNileOverchargeExpiresWithinFiveBusinessDays() {
        Map<String, Object> e = owner.sql("""
                        select x.state, x.exposure_minor, x.deadline_date,
                               platform_business_days_between(x.calendar_id, date '2026-12-02', x.deadline_date) as bd
                        from disputes.v_exception x
                        where x.tenant_id = cast(:t as uuid) and x.type = 'FEE_OVERCHARGE' and x.awb = 'NE7204107783'
                        """).param("t", SEED).query().singleRow();
        assertThat(e.get("state")).isEqualTo("OPEN");
        assertThat(((Number) e.get("exposure_minor")).longValue()).isEqualTo(1710L);
        assertThat(((Number) e.get("bd")).intValue()).isBetween(1, 5);
    }

    @Test
    void theSwiftTrioIsDeliveredInOctoberAndUnremitted() {
        Map<String, LocalDate> trio = Map.of("SW40319948", LocalDate.of(2026, 10, 4), "SW40319970",
                LocalDate.of(2026, 10, 5), "SW40320058", LocalDate.of(2026, 10, 7));
        for (Map.Entry<String, LocalDate> t : trio.entrySet()) {
            Map<String, Object> s = owner.sql("""
                            select status, delivered_on, reference_only from commerce.v_shipment
                            where tenant_id = cast(:t as uuid) and awb = :awb
                            """).param("t", SEED).param("awb", t.getKey()).query().singleRow();
            assertThat(s.get("status")).as(t.getKey()).isEqualTo("DELIVERED");
            assertThat(((java.sql.Date) s.get("delivered_on")).toLocalDate()).isEqualTo(t.getValue());
            assertThat(s.get("reference_only")).isEqualTo(true);
            // in the go-live pending-COD export, on no remittance statement
            Map<String, Long> lines = counts("""
                    select s.kind, count(*) from intake.v_statement_line l
                    join intake.v_statement s on s.id = l.statement_id
                    where l.tenant_id = cast(:t as uuid) and l.awb = '%s' group by 1
                    """.formatted(t.getKey()));
            assertThat(lines).as(t.getKey()).containsExactly(Map.entry("OPENING_ITEMS", 1L));
        }
    }

    @Test
    void theTourSampleFilesAreStoredAsSampleDocuments() {
        List<String> names = owner.sql("""
                        select file_name from document where tenant_id = cast(:t as uuid) and kind = 'SAMPLE'
                        order by file_name
                        """).param("t", SEED).query(String.class).list();
        assertThat(names).containsExactlyInAnyOrder("nile-statement-2026-11-26.xlsx", "pcb-statement-2026-11.xlsx",
                "pcb-statement-2026-12-02.xlsx",
                "swift-claim-response.csv", "swift-statement-2026-10-rev2.csv", "swift-statement-2026-10.csv",
                "own-riders-2026-12-01.csv", "ride-185.jpg", "giftwrap-940.jpg", "cairo-print-bank-letter.pdf",
                "dtb-statement-2026-12-02.mt940", "labels-r2a.json", "alx-statement-2026-12-01.csv",
                "jcc-5521-qr.txt", "kemetpay-payout-2026-12-01.csv", "labels-r2c.json", "np-88213-qr.txt",
                "rsf-inv-2026-1187.xml", "salla-wallet-2026-12-02.csv", "souqly-statement-2026-11-22.xlsx");
        Map<String, Object> meta = new LinkedHashMap<>(owner.sql("""
                        select metadata->>'tourStep' as step, size_bytes from document
                        where tenant_id = cast(:t as uuid) and file_name = 'pcb-statement-2026-11.xlsx'
                        """).param("t", SEED).query().singleRow());
        assertThat(meta.get("step")).isEqualTo("8");
        assertThat(((Number) meta.get("size_bytes")).longValue())
                .isEqualTo(world.file("pcb-statement-2026-11.xlsx").length);
    }

    // --- R2a (r2a 9) -------------------------------------------------------------------------------------------------

    @Test
    void eg01RunsInBooksModeWithTheR2aMoneyAccounts() {
        assertThat(owner.sql("select mode from legal_entity where id = :e").param("e", SeedIds.EG01)
                .query(String.class).single()).isEqualTo("BOOKS");
        Map<String, Long> accounts = counts("""
                select code || ':' || kind, count(*) from banking.money_account
                where tenant_id = cast(:t as uuid) and code in ('DTB-EGP', 'PCB-EGP', 'CASH-HO') group by 1
                """);
        assertThat(accounts).containsEntry("CASH-HO:CASH_BOX", 1L).containsEntry("DTB-EGP:BANK", 1L);
    }

    @Test
    void theFirstRunIsReleasedAndTheTourBillsWaitAsDrafts() {
        assertThat(owner.sql("""
                        select state from payables.payment_run where tenant_id = cast(:t as uuid)
                        and number = 'RUN-EG01-2026-000001'
                        """).param("t", SEED).query(String.class).single()).isEqualTo("RELEASED");
        Map<String, Long> bills = counts("""
                select vendor_invoice_number || ':' || state, count(*) from payables.bill
                where tenant_id = cast(:t as uuid) and vendor_invoice_number is not null group by 1
                """);
        assertThat(bills).containsEntry("MOS-77901:SUBMITTED", 1L).containsEntry("AGW-INV-5521:SUBMITTED", 1L)
                .containsEntry("CPH-2026-0981:APPROVED", 1L).doesNotContainKey("DP-INV-2026-1069:DRAFT");
        assertThat(bills.keySet()).noneMatch(key -> key.startsWith("DP-INV-2026-1187:"));
    }

    @Test
    void novemberPayrollIsPostedAndItsTaxPaymentsWaitForApproval() {
        assertThat(counts("""
                select account_code, sum(balance_minor) from ledger.v_open_item
                where tenant_id = cast(:t as uuid) and closed_on is null and key_prefix in ('PAYROLL', 'SI', 'SALTAX')
                group by 1
                """)).isEqualTo(Map.of("2430", -15_673_000L, "2440", -5_712_000L, "2450", -1_415_000L));
        assertThat(counts("""
                select kind || ':' || state, sum(amount_minor) from payables.payment
                where tenant_id = cast(:t as uuid) and kind = 'TAX' group by 1
                """)).isEqualTo(Map.of("TAX:REQUESTED", 7_127_000L));
    }

    // --- R2c (r2c 9) -------------------------------------------------------------------------------------------------

    @Test
    void theKsaEntityHasItsWalletBankAndTradeStatements() {
        assertThat(counts("""
                select s.kind || ':' || s.state, count(*) from intake.v_statement s
                join legal_entity e on e.id = s.entity_id
                where s.tenant_id = cast(:t as uuid) and e.code = 'SA01' group by 1
                """)).containsEntry("WALLET:BANKED", 24L).containsEntry("BANK:POSTED", 3L)
                .containsEntry("STOCK_SNAPSHOT:PUBLISHED", 2L);
    }

    // --- R2b (r2b 9): the month-end template ----------------------------------------------------------------------------

    @Test
    void monthEndIsPromotedWithItsPlantedCloseFindings() {
        Map<String, Object> tenant = owner.sql("""
                        select kind, scenario, as_of_date from tenant where id = cast(:t as uuid)
                        """).param("t", MONTH_END).query().singleRow();
        assertThat(tenant.get("kind")).isEqualTo("SEED");
        assertThat(tenant.get("scenario")).isEqualTo("month-end");
        assertThat(((java.sql.Date) tenant.get("as_of_date")).toLocalDate()).isEqualTo(LocalDate.of(2026, 12, 7));
        Map<String, String> checks = new TreeMap<>();
        owner.sql("""
                        select t.check_key, coalesce(t.last_check_status, 'PENDING') from close.close_task t
                        join ledger.v_fiscal_period p on p.id = t.period_id
                        where t.tenant_id = cast(:t as uuid) and p.code = '2026-11' and t.check_key is not null
                          and p.entity_id in (select id from legal_entity where code = 'EG01')
                        """).param("t", MONTH_END)
                .query((rs, n) -> checks.put(rs.getString(1), rs.getString(2))).list();
        // planted: PCB line 9, three coverage findings, the fee-invoice tie-out, the stock count not trued up
        assertThat(checks).containsEntry("bank_reconciled", "FAIL").containsEntry("output_coverage", "FAIL")
                .containsEntry("fee_vat_pending", "WARN").containsEntry("inventory_true_up", "PENDING")
                .containsEntry("events_posted", "PASS").containsEntry("trial_balance", "PASS")
                .containsEntry("open_items_tie", "PASS").containsEntry("suspense_zero", "PASS")
                .containsEntry("ap_advances_tie", "PASS").containsEntry("journals_numbered", "PASS");
        assertThat(owner.sql("""
                        select count(*) from webhook_inbox where tenant_id = cast(:t as uuid) and status = 'FAILED'
                        """).param("t", MONTH_END).query(Long.class).single()).as("the late order 8447").isEqualTo(1);
    }
}
