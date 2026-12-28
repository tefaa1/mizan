package app.mizan.reporting;

import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.text.CsvSafe;
import app.mizan.reporting.ReportingFixture.Line;
import app.mizan.reporting.ReportingFixture.OpenCod;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reporting end to end over upstream rows inserted by SQL (docs/spec/reporting.md 10): the cockpit tiles, the waterfall
 * bands and invariant, the aging buckets, the statement of account, the reconciliation status, exports with their
 * tie-out, the journal feed, isolation and permissions. Requests go through MockMvc with a signed-in session (and CSRF
 * for POST).
 */
@PlatformDataTest
class ReportingIT {

    static final LocalDate TODAY = ReportingFixture.TODAY;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    // --- helpers ----------------------------------------------------------------------------------------------------

    JsonNode getJson(ReportingFixture f, String path, String... params) throws Exception {
        MockHttpServletRequestBuilder request = get(path)
                .with(session(f.tenant, f.user, List.of(f.entity), "reports:read", "exports:run"));
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        String body = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }

    static long tile(JsonNode cockpit, String key) {
        for (JsonNode tile : cockpit.get("tiles")) {
            if (tile.get("key").asString().equals(key)) {
                return tile.get("amountMinor").asLong();
            }
        }
        throw new AssertionError("no tile " + key);
    }

    static long tileCount(JsonNode cockpit, String key) {
        for (JsonNode tile : cockpit.get("tiles")) {
            if (tile.get("key").asString().equals(key)) {
                return tile.get("count").asLong();
            }
        }
        throw new AssertionError("no tile " + key);
    }

    static long band(JsonNode waterfall, String key) {
        for (JsonNode band : waterfall.get("bands")) {
            if (band.get("key").asString().equals(key)) {
                return band.get("amountMinor").asLong();
            }
        }
        throw new AssertionError("no band " + key);
    }

    static boolean absent(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull();
    }

    static long bandSum(JsonNode waterfall) {
        long sum = 0;
        for (JsonNode band : waterfall.get("bands")) {
            sum += band.get("amountMinor").asLong();
        }
        return sum;
    }

    long gap(ReportingFixture f) throws Exception {
        return tile(getJson(f, "/api/cockpit"), "unexplained-cod-gap");
    }

    long sumPostings(ReportingFixture f, String sqlFilter) {
        return f.owner.sql("""
                        select coalesce(sum(p.functional_amount_minor), 0)
                        from ledger.posting p
                        join ledger.account a on a.id = p.account_id
                        left join ledger.journal j on j.id = p.journal_id
                        left join ledger.business_event e on e.id = j.business_event_id
                        where p.entity_id = :e and
                        """ + sqlFilter)
                .param("e", f.entity)
                .query(Long.class)
                .single();
    }

    List<WaterfallCheckRow> checks(ReportingFixture f) {
        return f.owner.sql("""
                        select check_id, difference_minor from reporting.v_waterfall_check where entity_id = :e
                        order by check_id
                        """)
                .param("e", f.entity)
                .query((rs, n) -> new WaterfallCheckRow(rs.getString(1), rs.getLong(2)))
                .list();
    }

    record WaterfallCheckRow(String checkId, long difference) {
    }

    static final String S_ACCOUNTS = "a.code in ('1200', '1210', '2100')";

    // --- the cockpit, the waterfall and the aging on the generator world --------------------------------------------

    @Test
    void cockpitTilesWaterfallBandsAndAgingTieOnTheGeneratorWorld() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        f.exception(firstProvider(f), "NE-EXP-1", "OPEN", 15_000, TODAY.plusDays(2));
        f.exception(firstProvider(f), "NE-EXP-2", "IN_CLAIM", 7_500, TODAY.plusDays(3));
        f.exception(firstProvider(f), "NE-LATER", "OPEN", 99_000, TODAY.plusDays(40));
        f.exception(firstProvider(f), "NE-PAST", "OPEN", 11_000, TODAY.minusDays(1));
        f.approval("PENDING", 50_000);
        f.approval("APPROVED", 70_000);

        JsonNode cockpit = getJson(f, "/api/cockpit");
        assertThat(cockpit.get("asOfDate").asString()).isEqualTo(TODAY.toString());
        assertThat(cockpit.get("currency").asString()).isEqualTo("EGP");
        List<String> keys = new ArrayList<>();
        cockpit.get("tiles").forEach(t -> keys.add(t.get("key").asString()));
        assertThat(keys).containsExactly("cash-at-banks", "cash-at-couriers", "in-transit", "unexplained-cod-gap",
                "claims-expiring", "pending-approvals", "recovered-this-month");

        long banks = sumPostings(f, "a.code in ('1110', '1120') and p.document_date <= '2026-12-02'");
        long courier = sumPostings(f, "a.code = '1200'");
        long transit = sumPostings(f, "a.code = '1210' and p.document_date <= '2026-12-02'");
        assertThat(tile(cockpit, "cash-at-banks")).isEqualTo(banks).isPositive();
        assertThat(tileCount(cockpit, "cash-at-banks")).isEqualTo(f.moneyAccounts.size());
        assertThat(tile(cockpit, "cash-at-couriers")).isEqualTo(courier).isPositive();
        assertThat(tileCount(cockpit, "cash-at-couriers")).isEqualTo(f.openCod().size());
        assertThat(tile(cockpit, "in-transit")).isEqualTo(transit);
        assertThat(tileCount(cockpit, "in-transit")).isEqualTo(f.openRemittances().size());
        assertThat(tile(cockpit, "claims-expiring")).isEqualTo(22_500);
        assertThat(tileCount(cockpit, "claims-expiring")).isEqualTo(2);
        assertThat(tile(cockpit, "pending-approvals")).isEqualTo(50_000);
        assertThat(tileCount(cockpit, "pending-approvals")).isEqualTo(1);
        assertThat(tile(cockpit, "recovered-this-month")).isZero();

        // the gap: every courier posting not yet explained by a bank credit (independent formula, reporting.md 3)
        long courierAll = sumPostings(f, S_ACCOUNTS + " and p.document_date <= '2026-12-02'");
        long courierInBankJournals = sumPostings(f,
                S_ACCOUNTS + " and e.event_type = 'BankLineMatched' and p.document_date <= '2026-12-02'");
        long expectedGap = courierAll - courierInBankJournals - f.matchedBankMinor;
        assertThat(tile(cockpit, "unexplained-cod-gap")).isEqualTo(expectedGap);

        // the to-date waterfall: its unexplained band is the cockpit's gap, and its bands sum to the total
        JsonNode toDate = getJson(f, "/api/reports/waterfall");
        assertThat(absent(toDate.path("period"))).isTrue();
        assertThat(band(toDate, "unexplained")).isEqualTo(tile(cockpit, "unexplained-cod-gap"));
        assertThat(bandSum(toDate)).isEqualTo(toDate.get("totalMinor").asLong());
        assertThat(toDate.get("balanced").asBoolean()).isTrue();
        assertThat(band(toDate, "banked")).isEqualTo(f.matchedBankMinor);
        assertThat(toDate.get("inTransitMinor").asLong()).isEqualTo(transit);

        // November: bands sum to the total; exchanges and return pickups are their Cash-at-courier nets
        JsonNode november = getJson(f, "/api/reports/waterfall", "period", "2026-11");
        assertThat(november.get("period").asString()).isEqualTo("2026-11");
        assertThat(november.get("from").asString()).isEqualTo("2026-11-01");
        assertThat(november.get("to").asString()).isEqualTo("2026-11-30");
        List<String> bandKeys = new ArrayList<>();
        november.get("bands").forEach(b -> bandKeys.add(b.get("key").asString()));
        assertThat(bandKeys).containsExactly("exchanges", "return-pickups", "exchange-netting", "fees", "banked",
                "recovered", "written-off", "unexplained");
        assertThat(bandSum(november)).isEqualTo(november.get("totalMinor").asLong());
        long exchanges = sumPostings(f, "a.code = '1200' and e.event_type = 'ExchangeDelivered'"
                + " and p.document_date between '2026-11-01' and '2026-11-30'");
        long returnPickups = sumPostings(f, "a.code = '1200' and e.event_type = 'ReturnPickupRefundPaidByCourier'"
                + " and p.document_date between '2026-11-01' and '2026-11-30'");
        assertThat(band(november, "exchanges")).isEqualTo(exchanges);
        assertThat(band(november, "return-pickups")).isEqualTo(returnPickups).isLessThanOrEqualTo(0);
        assertThat(band(november, "exchange-netting")).isEqualTo(-(exchanges + returnPickups));
        if (!f.exchangeAwbs.isEmpty()) {
            assertThat(exchanges).isPositive();
        }
        if (!f.returnPickupAwbs.isEmpty()) {
            assertThat(returnPickups).isNegative();
        }
        long fees = -sumPostings(f, S_ACCOUNTS + " and e.event_type = 'RemittanceVerified'"
                + " and p.document_date between '2026-11-01' and '2026-11-30'");
        assertThat(band(november, "fees")).isEqualTo(fees).isPositive();
        // the brought-forward of November is the opening (go-live) balance of the courier accounts
        long opening = sumPostings(f, S_ACCOUNTS + " and e.event_type = 'GoLiveApproved'");
        JsonNode components = november.get("components");
        long broughtForward = 0;
        for (JsonNode c : components) {
            if (c.get("key").asString().equals("brought-forward")) {
                broughtForward = c.get("amountMinor").asLong();
            }
        }
        assertThat(broughtForward).isEqualTo(opening).isPositive();
        // the OPENING period: the go-live balances are COD due, nothing explained yet
        JsonNode openingPeriod = getJson(f, "/api/reports/waterfall", "period", "OPENING");
        assertThat(openingPeriod.get("totalMinor").asLong()).isEqualTo(opening);
        assertThat(band(openingPeriod, "unexplained")).isEqualTo(opening);

        // the invariant: zero for every window
        assertThat(checks(f)).extracting(WaterfallCheckRow::checkId)
                .contains("waterfall:to-date", "waterfall:OPENING", "waterfall:2026-11", "waterfall:2026-12");
        assertThat(checks(f)).allSatisfy(c -> assertThat(c.difference()).as(c.checkId()).isZero());

        // aging: the total is the cockpit's cash-at-couriers, the buckets and the providers add up
        JsonNode aging = getJson(f, "/api/reports/cash-at-courier-aging");
        assertThat(aging.get("totalMinor").asLong()).isEqualTo(tile(cockpit, "cash-at-couriers"));
        assertThat(aging.get("count").asLong()).isEqualTo(tileCount(cockpit, "cash-at-couriers"));
        List<String> bucketKeys = new ArrayList<>();
        long bucketSum = 0;
        long bucketCount = 0;
        for (JsonNode b : aging.get("buckets")) {
            bucketKeys.add(b.get("key").asString());
            bucketSum += b.get("amountMinor").asLong();
            bucketCount += b.get("count").asLong();
        }
        assertThat(bucketKeys).containsExactly("0-7", "8-14", "15-30", "30-plus");
        assertThat(bucketSum).isEqualTo(aging.get("totalMinor").asLong());
        assertThat(bucketCount).isEqualTo(aging.get("count").asLong());
        long providerSum = 0;
        for (JsonNode p : aging.get("providers")) {
            providerSum += p.get("totalMinor").asLong();
            long inner = 0;
            for (JsonNode b : p.get("buckets")) {
                inner += b.get("amountMinor").asLong();
            }
            assertThat(inner).isEqualTo(p.get("totalMinor").asLong());
        }
        assertThat(providerSum).isEqualTo(aging.get("totalMinor").asLong());
        // the buckets age by business days of the entity calendar
        long expectedOld = f.owner.sql("""
                        select coalesce(sum(o.balance_minor), 0) from ledger.open_item o
                        join ledger.account a on a.id = o.account_id
                        where o.entity_id = :e and a.code = '1200' and o.balance_minor <> 0
                          and platform_business_days_between(:cal, o.opened_on, :today) > 30
                        """)
                .param("e", f.entity).param("cal", f.calendar).param("today", TODAY)
                .query(Long.class).single();
        assertThat(aging.get("buckets").get(3).get("amountMinor").asLong()).isEqualTo(expectedOld);
        // one provider only
        UUID provider = f.parties.get(firstProvider(f));
        JsonNode one = getJson(f, "/api/reports/cash-at-courier-aging", "providerPartyId", provider.toString());
        assertThat(one.get("providers")).allSatisfy(p ->
                assertThat(p.get("providerPartyId").asString()).isEqualTo(provider.toString()));
    }

    String firstProvider(ReportingFixture f) {
        return f.openCod().getFirst().provider();
    }

    // --- the gap moves by exactly the bank credits and the recoveries -----------------------------------------------

    @Test
    void gapFallsByMatchedBankCreditsAndRecoveriesAndTheInvariantCatchesStrayPostings() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        long g0 = gap(f);

        // a short bank credit on an open remittance: the gap falls by the bank amount, not the remittance amount
        String remittance = f.openRemittances().getFirst();
        long open = f.openItemBalance("1210", remittance);
        long bankAmount = open - 500;
        UUID match = f.bookMatch("1110", "SHORT-1", TODAY, bankAmount, List.of(remittance));
        f.rebuildOpenItems();
        long g1 = gap(f);
        assertThat(g0 - g1).isEqualTo(bankAmount);

        // reversing the match puts it back
        f.journal("BankMatchReversed", "R-1", TODAY, "Reversal", List.of(
                Line.of("1110", -bankAmount), new Line("1210", open, remittance, remittance.split(":")[1]),
                Line.of("5220", -500)), match);
        f.rebuildOpenItems();
        assertThat(gap(f)).isEqualTo(g0);

        // a COD recovery by credit note: Dr REMIT:{p}:CN-1 / Cr SHIPMENT; the gap falls by the amount recovered
        OpenCod cod = f.openCod().getFirst();
        long recovered = Math.min(cod.balance(), 25_000);
        String creditNote = "REMIT:" + cod.provider() + ":CN-1";
        f.journal("ClaimRecovered", "CN-1", TODAY, "Credit note CN-1", List.of(
                new Line("1210", recovered, creditNote, cod.provider()),
                new Line("1200", -recovered, cod.key(), cod.provider())));
        UUID exception = f.exception(cod.provider(), cod.awb(), "RECOVERED", recovered, TODAY.plusDays(10));
        f.recovery(cod.provider(), exception, recovered, TODAY);
        f.rebuildOpenItems();
        JsonNode cockpit = getJson(f, "/api/cockpit");
        assertThat(g0 - tile(cockpit, "unexplained-cod-gap")).isEqualTo(recovered);
        assertThat(tile(cockpit, "recovered-this-month")).isEqualTo(recovered);
        assertThat(tileCount(cockpit, "recovered-this-month")).isEqualTo(1);
        assertThat(band(getJson(f, "/api/reports/waterfall"), "recovered")).isEqualTo(recovered);

        // the credit note banked later does not explain the same money twice
        f.bookMatch("1110", "CN-1", TODAY, recovered, List.of(creditNote));
        f.rebuildOpenItems();
        assertThat(g0 - gap(f)).isEqualTo(recovered);

        // a write-off explains what it writes off
        OpenCod other = f.openCod().stream().filter(c -> !c.key().equals(cod.key())).findFirst().orElseThrow();
        f.journal("WriteOffApproved", "WO-1", TODAY, "Write-off", List.of(
                Line.of("6900", other.balance()), new Line("1200", -other.balance(), other.key(), other.provider())));
        f.rebuildOpenItems();
        JsonNode toDate = getJson(f, "/api/reports/waterfall");
        assertThat(band(toDate, "written-off")).isEqualTo(other.balance());
        assertThat(g0 - band(toDate, "unexplained")).isEqualTo(recovered + other.balance());
        assertThat(bandSum(toDate)).isEqualTo(toDate.get("totalMinor").asLong());
        assertThat(checks(f)).allSatisfy(c -> assertThat(c.difference()).as(c.checkId()).isZero());

        // a courier posting no class explains breaks the invariant, in the windows that hold it
        f.journal("ManualAdjustment", "ADJ-1", TODAY, "Unclassified", List.of(
                new Line("1200", 10_000, "SHIPMENT:STRAY-1", cod.provider()), Line.of("4100", -10_000)));
        f.rebuildOpenItems();
        assertThat(checks(f)).filteredOn(c -> c.checkId().equals("waterfall:to-date"))
                .singleElement().extracting(WaterfallCheckRow::difference).isEqualTo(-10_000L);
        assertThat(checks(f)).filteredOn(c -> c.checkId().equals("waterfall:2026-12"))
                .singleElement().extracting(WaterfallCheckRow::difference).isEqualTo(-10_000L);
        assertThat(checks(f)).filteredOn(c -> c.checkId().equals("waterfall:2026-11"))
                .singleElement().extracting(WaterfallCheckRow::difference).isEqualTo(0L);
        JsonNode broken = getJson(f, "/api/reports/waterfall");
        assertThat(broken.get("balanced").asBoolean()).isFalse();
    }

    // --- exports ----------------------------------------------------------------------------------------------------

    /**
     * Fix M7: in BOOKS mode the OPENING period's export leaves the opening journal out too. Its 3900 offset is never
     * exported, so exporting the rest of it gave a file whose debits and credits differed.
     */
    @Test
    void aBooksModeExportOfTheOpeningPeriodLeavesTheOpeningJournalOutAndBalances() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        owner().sql("update legal_entity set mode = 'BOOKS' where id = :id").param("id", f.entity).update();
        String created = mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\": \"GENERIC_CSV\", \"period\": \"OPENING\"}")
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mode").value("BOOKS"))
                .andExpect(jsonPath("$.tieOut.matches").value(true))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode tieOut = json.readTree(created).get("tieOut");
        assertThat(tieOut.get("exportedDebitMinor").asLong()).isEqualTo(tieOut.get("exportedCreditMinor").asLong());
        long opening = 0;
        for (JsonNode x : tieOut.get("excluded")) {
            if (x.get("kind").asString().equals("GoLiveApproved")) {
                opening = x.get("journalCount").asLong();
            }
        }
        assertThat(opening).isEqualTo(1);
        mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\": \"JSON_FEED\", \"period\": \"OPENING\"}")
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tieOut.matches").value(true));
    }

    @Test
    void exportsAreIdempotentInjectionSafeAndTieOut() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        String body = "{\"target\": \"GENERIC_CSV\", \"period\": \"2026-11\"}";
        String first = mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.state").value("READY"))
                .andExpect(jsonPath("$.mode").value("FINANCE_OPS"))
                .andExpect(jsonPath("$.tieOut.matches").value(true))
                .andExpect(jsonPath("$.tieOut.state").value("MATCHES"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode job = json.readTree(first);
        String id = job.get("id").asString();
        assertThat(job.get("documentId").asString()).isEqualTo(id);
        assertThat(job.get("checksumSha256").asString()).matches("^[0-9a-f]{64}$");
        assertThat(job.get("subjectKey").asString()).isEqualTo("export:GENERIC_CSV:" + f.entity + ":2026-11:1");
        JsonNode tieOut = job.get("tieOut");
        assertThat(tieOut.get("rows")).isNotEmpty();
        Set<String> tieOutAccounts = new HashSet<>();
        for (JsonNode row : tieOut.get("rows")) {
            assertThat(row.get("differenceMinor").asLong()).as(row.toString()).isZero();
            tieOutAccounts.add(row.get("accountCode").asString());
        }
        assertThat(tieOutAccounts).contains("1200", "1210", "4100", "5210").doesNotContain("1110", "1120", "3900");
        assertThat(tieOut.get("exportedDebitMinor").asLong()).isEqualTo(tieOut.get("exportedCreditMinor").asLong());
        List<String> excludedKinds = new ArrayList<>();
        long bankJournals = 0;
        for (JsonNode x : tieOut.get("excluded")) {
            excludedKinds.add(x.get("kind").asString());
            if (x.get("kind").asString().equals("BankLineMatched")) {
                bankJournals = x.get("journalCount").asLong();
            }
        }
        assertThat(excludedKinds).contains("BankLineMatched", "GoLiveApproved", "NON_EXPORTABLE_ACCOUNTS");
        assertThat(bankJournals).isPositive();
        // the 1200 row ties to the ledger's November movement on Cash at courier, excluding bank journals
        long cacMovement = sumPostings(f, "a.code = '1200' and p.document_date between '2026-11-01' and '2026-11-30'"
                + " and coalesce(e.event_type, '') not in ('BankLineMatched', 'GoLiveApproved')");
        for (JsonNode row : tieOut.get("rows")) {
            if (row.get("accountCode").asString().equals("1200")) {
                assertThat(row.get("ledgerMinor").asLong()).isEqualTo(cacMovement);
            }
        }

        // the file: an account column, plain numbers, no formula, no bank or opening-clearing rows
        byte[] file = mvc.perform(get("/api/documents/" + id + "/content")
                        .with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        String csv = new String(file, StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines[0]).contains("account_code");
        assertThat(lines.length).isGreaterThan(2);
        for (int i = 1; i < lines.length; i++) {
            String[] cells = lines[i].split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
            for (String cell : cells) {
                assertThat(CsvSafe.isFormulaSafe(cell, true)).as(cell).isTrue();
            }
            assertThat(cells[2]).isNotIn("1110", "1120", "3900");
        }

        // the same content again: the same export, 200
        mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.version").value(1));

        // a new November posting: version 2
        f.journal("OrderDelivered", "LATE-1", LocalDate.of(2026, 11, 30), "Late delivery", List.of(
                new Line("1200", 12_345, "SHIPMENT:LATE-1", firstProvider(f)), Line.of("4100", -12_345)));
        f.rebuildOpenItems();
        String second = mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.tieOut.matches").value(true))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String secondId = json.readTree(second).get("id").asString();
        assertThat(secondId).isNotEqualTo(id);

        // a JSON feed export of the same period
        mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\": \"JSON_FEED\", \"period\": \"2026-11\"}")
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.target").value("JSON_FEED"))
                .andExpect(jsonPath("$.tieOut.matches").value(true));

        // list, get, audit
        JsonNode list = getJson(f, "/api/exports");
        assertThat(list.get("total").asLong()).isEqualTo(3);
        assertThat(list.get("items").get(0).get("target").asString()).isEqualTo("JSON_FEED");
        mvc.perform(get("/api/exports/" + secondId).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.tieOut.rows").isArray());
        mvc.perform(get("/api/exports/" + Ids.newId())
                        .with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("export_not_found"));
        assertThat(f.owner.sql("""
                        select count(*) from audit_event where tenant_id = :t and action = 'export.created'
                        """).param("t", f.tenant).query(Long.class).single()).isEqualTo(3);

        // validation and unknown periods
        mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\": \"GENERIC_CSV\", \"period\": \"Nov\"}")
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\": \"GENERIC_CSV\", \"period\": \"2027-01\"}")
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("period_not_found"));
    }

    // --- journal feed -----------------------------------------------------------------------------------------------

    @Test
    void journalFeedPagesThroughEveryExportableJournalOnce() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        long expected = f.owner.sql("""
                        select count(*) from ledger.journal j
                        join ledger.business_event e on e.id = j.business_event_id
                        where j.entity_id = :e and e.event_type not in ('BankLineMatched', 'GoLiveApproved')
                        """)
                .param("e", f.entity).query(Long.class).single();
        Set<String> seen = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            JsonNode page = cursor == null ? getJson(f, "/api/journal-feed", "limit", "40")
                    : getJson(f, "/api/journal-feed", "limit", "40", "cursor", cursor);
            for (JsonNode entry : page.get("items")) {
                assertThat(seen.add(entry.get("journalId").asString())).isTrue();
                assertThat(entry.get("sourceType").asString()).isNotIn("BankLineMatched", "GoLiveApproved");
                long debit = 0;
                long credit = 0;
                for (JsonNode line : entry.get("lines")) {
                    debit += line.get("debitMinor").asLong();
                    credit += line.get("creditMinor").asLong();
                }
                assertThat(debit).isEqualTo(credit).isEqualTo(entry.get("amountMinor").asLong());
            }
            cursor = absent(page.path("nextCursor")) ? null : page.get("nextCursor").asString();
            pages++;
        } while (cursor != null && pages < 1000);
        assertThat(seen).hasSize((int) expected);
        assertThat(pages).isGreaterThan(1);

        JsonNode november = getJson(f, "/api/journal-feed", "period", "2026-11", "limit", "500");
        assertThat(november.get("items")).allSatisfy(e ->
                assertThat(e.get("periodCode").asString()).isEqualTo("2026-11"));

        mvc.perform(get("/api/journal-feed").param("cursor", "garbage!")
                        .with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_cursor"));
        mvc.perform(get("/api/journal-feed").param("limit", "501")
                        .with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));
    }

    // --- statement of account and reconciliation status -------------------------------------------------------------

    @Test
    void statementOfAccountRunsTheBalanceAndReconciliationStatusCountsTheLines() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        String provider = firstProvider(f);
        UUID party = f.parties.get(provider);
        JsonNode soa = getJson(f, "/api/reports/statement-of-account", "partyId", party.toString(),
                "from", "2026-11-01", "to", "2026-11-30");
        assertThat(soa.get("partyCode").asString()).isEqualTo(provider);
        assertThat(soa.get("titleAr").asString()).isEqualTo("كشف حساب");
        long openingExpected = f.owner.sql("""
                        select coalesce(sum(p.functional_amount_minor), 0) from ledger.posting p
                        join ledger.account a on a.id = p.account_id
                        where p.entity_id = :e and a.code in ('1200', '1210', '2100') and p.party_id = :p
                          and p.document_date < '2026-11-01'
                        """)
                .param("e", f.entity).param("p", party).query(Long.class).single();
        long closingExpected = f.owner.sql("""
                        select coalesce(sum(p.functional_amount_minor), 0) from ledger.posting p
                        join ledger.account a on a.id = p.account_id
                        where p.entity_id = :e and a.code in ('1200', '1210', '2100') and p.party_id = :p
                          and p.document_date <= '2026-11-30'
                        """)
                .param("e", f.entity).param("p", party).query(Long.class).single();
        assertThat(soa.get("openingBalanceMinor").asLong()).isEqualTo(openingExpected);
        assertThat(soa.get("closingBalanceMinor").asLong()).isEqualTo(closingExpected);
        long running = soa.get("openingBalanceMinor").asLong();
        assertThat(soa.get("lines")).isNotEmpty();
        for (JsonNode line : soa.get("lines")) {
            running += line.get("debitMinor").asLong() - line.get("creditMinor").asLong();
            assertThat(line.get("balanceMinor").asLong()).isEqualTo(running);
            assertThat(line.get("documentTypeLabelAr").asString()).isNotBlank();
        }
        assertThat(running).isEqualTo(closingExpected);
        assertThat(soa.get("aging")).hasSize(4);

        String csv = mvc.perform(get("/api/reports/statement-of-account").param("partyId", party.toString())
                        .param("from", "2026-11-01").param("to", "2026-11-30").param("format", "csv")
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith(CsvSafe.BOM);
        assertThat(csv.split("\r\n")).hasSize(soa.get("lines").size() + 3);

        mvc.perform(get("/api/reports/statement-of-account").param("partyId", Ids.newId().toString())
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("party_not_found"));
        mvc.perform(get("/api/reports/statement-of-account").param("partyId", party.toString())
                        .param("from", "2026-11-30").param("to", "2026-11-01")
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_range"));

        // reconciliation status: a proposal waiting for review, an ambiguous one, the matched and the leftovers
        UUID account = f.moneyAccounts.values().iterator().next();
        UUID statement = Ids.newId();
        f.matchedLine(account, statement, 1, TODAY, 1_000, "waiting", "W-1", "PROPOSED", "PROPOSED", "AMOUNT_DATE",
                false, "REMIT:X:W-1");
        f.matchedLine(account, statement, 2, TODAY, 2_000, "ambiguous", "A-1", "PROPOSED", "PROPOSED", "SUBSET_SUM",
                true, "REMIT:X:A-1");
        f.bankLine(account, statement, 3, LocalDate.of(2026, 10, 1), 3_000, "old", "O-1", "UNMATCHED", null);
        long lineCount = f.owner.sql("select count(*) from banking.bank_line where entity_id = :e")
                .param("e", f.entity).query(Long.class).single();
        long matched = f.owner.sql("select count(*) from banking.bank_line where entity_id = :e and state = 'MATCHED'")
                .param("e", f.entity).query(Long.class).single();
        long unmatched = f.owner.sql(
                        "select count(*) from banking.bank_line where entity_id = :e and state = 'UNMATCHED'")
                .param("e", f.entity).query(Long.class).single();
        JsonNode status = getJson(f, "/api/reports/reconciliation-status");
        JsonNode total = null;
        for (JsonNode row : status.get("rows")) {
            if (absent(row.path("source")) && absent(row.path("strategy"))) {
                total = row;
            }
        }
        assertThat(total).isNotNull();
        assertThat(total.get("lineCount").asLong()).isEqualTo(lineCount);
        assertThat(total.get("matchedCount").asLong()).isEqualTo(matched);
        assertThat(total.get("autoMatchedCount").asLong()).isEqualTo(matched);
        assertThat(status.get("reviewQueue").get("waiting").asLong()).isEqualTo(1);
        assertThat(status.get("reviewQueue").get("ambiguous").asLong()).isEqualTo(1);
        assertThat(status.get("reviewQueue").get("oldestProposedOn").asString()).isEqualTo(TODAY.toString());
        long leftovers = 0;
        for (JsonNode b : status.get("leftovers")) {
            leftovers += b.get("count").asLong();
        }
        assertThat(leftovers).isEqualTo(unmatched);
        assertThat(status.get("leftovers").get(3).get("count").asLong()).isPositive();
        mvc.perform(get("/api/reports/reconciliation-status").param("moneyAccountId", Ids.newId().toString())
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("money_account_not_found"));
    }

    // --- isolation --------------------------------------------------------------------------------------------------

    @Test
    void otherTenantsAndOtherEntitiesSeeNothing() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        String export = json.readTree(mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\": \"GENERIC_CSV\", \"period\": \"2026-11\"}")
                        .with(xsrf()).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).get("id").asString();

        // another entity of the same tenant: its own (empty) world
        UUID sibling = createEntity(f.tenant, "EG02");
        var siblingSession = session(f.tenant, f.user, List.of(sibling), "reports:read", "exports:run");
        JsonNode cockpit = json.readTree(mvc.perform(get("/api/cockpit").with(siblingSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        cockpit.get("tiles").forEach(t -> assertThat(t.get("amountMinor").asLong()).as(t.toString()).isZero());
        mvc.perform(get("/api/exports/" + export).with(siblingSession))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/exports").with(siblingSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/journal-feed").with(siblingSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        // the first entity's data is out of scope when asked for explicitly
        mvc.perform(get("/api/cockpit").header("X-Mizan-Entity", f.entity.toString()).with(siblingSession))
                .andExpect(status().isForbidden());

        // another tenant
        UUID otherTenant = createTenant("REAL");
        UUID otherUser = createUser(otherTenant, "finance-manager", "Other");
        UUID otherEntity = createEntity(otherTenant, "EG01");
        var otherSession = session(otherTenant, otherUser, List.of(otherEntity), "reports:read", "exports:run");
        JsonNode otherCockpit = json.readTree(mvc.perform(get("/api/cockpit").with(otherSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        otherCockpit.get("tiles").forEach(t -> assertThat(t.get("amountMinor").asLong()).isZero());
        mvc.perform(get("/api/reports/waterfall").with(otherSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalMinor").value(0));
        mvc.perform(get("/api/exports/" + export).with(otherSession)).andExpect(status().isNotFound());
        mvc.perform(get("/api/documents/" + export + "/content").with(otherSession))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/reports/statement-of-account").param("partyId", f.parties.get(firstProvider(f))
                        .toString()).with(otherSession))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("party_not_found"));
        // the database itself: the other tenant's app role sees none of the first tenant's checks
        assertThat(checks(f)).isNotEmpty();
    }

    // --- permissions ------------------------------------------------------------------------------------------------

    @Test
    void endpointsRequireTheirPermissionAndValidateParameters() throws Exception {
        ReportingFixture f = ReportingFixture.empty();
        List<String> reports = List.of("/api/cockpit", "/api/reports/waterfall", "/api/reports/cash-at-courier-aging",
                "/api/reports/reconciliation-status");
        for (String path : reports) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                    .andExpect(status().isForbidden());
            mvc.perform(get(path).with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                    .andExpect(status().isOk());
        }
        for (String path : List.of("/api/exports", "/api/journal-feed")) {
            mvc.perform(get(path).with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                    .andExpect(status().isForbidden());
            mvc.perform(get(path).with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                    .andExpect(status().isOk());
        }
        String body = "{\"target\": \"GENERIC_CSV\", \"period\": \"2026-11\"}";
        mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON).content(body).with(xsrf())
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isForbidden());
        // an empty period exports an empty file that still ties out
        mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON).content(body).with(xsrf())
                        .with(session(f.tenant, f.user, List.of(f.entity), "exports:run")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lineCount").value(0))
                .andExpect(jsonPath("$.tieOut.matches").value(true));
        mvc.perform(get("/api/reports/waterfall").param("period", "2026-13")
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(get("/api/reports/waterfall").param("period", "2025-01")
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("period_not_found"));
        mvc.perform(get("/api/reports/statement-of-account")
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isBadRequest());
    }
}
