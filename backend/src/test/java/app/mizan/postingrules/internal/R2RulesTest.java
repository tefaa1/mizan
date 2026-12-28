package app.mizan.postingrules.internal;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.JournalComposer.BySystemKey;
import app.mizan.ledger.JournalComposer.LineDraft;
import app.mizan.ledger.JournalKind;
import app.mizan.ledger.LineKind;
import app.mizan.postingrules.internal.ast.Rule;
import app.mizan.postingrules.internal.ast.RulesetDef;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The R2 rules (r2a 4.2/4.3, r2b 4.2/4.4, r2c 4.1-4.5) in the merged EG and KSA system rulesets: every R2 event type
 * has a rule, and the payloads of the specs turn into balanced lines with the expected accounts, keys and tax tags.
 */
class R2RulesTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static RulesetDef eg;
    static Set<String> chartKeys;

    @BeforeAll
    static void load() throws Exception {
        chartKeys = new HashSet<>();
        for (JsonNode a : EgRulesetsTest.read("ledger/chart-eg.json").path("accounts")) {
            if (a.hasNonNull("systemKey")) {
                chartKeys.add(a.get("systemKey").asString());
            }
        }
        eg = RulesetParser.parse(JdbcPostingRulesets.systemDefinition(JSON, "EG-SYSTEM"), chartKeys).orThrow();
    }

    @Test
    void everyR2EventTypeHasARuleAndKsaParses() throws Exception {
        for (String type : BusinessEventTypes.R2) {
            assertThat(eg.rulesFor(type)).as(type).isNotEmpty();
        }
        Set<String> ksaKeys = new HashSet<>();
        for (JsonNode a : EgRulesetsTest.read("ledger/chart-ksa.json").path("accounts")) {
            if (a.hasNonNull("systemKey")) {
                ksaKeys.add(a.get("systemKey").asString());
            }
        }
        RulesetDef ksa = RulesetParser.parse(JdbcPostingRulesets.systemDefinition(JSON, "KSA-SYSTEM"), ksaKeys)
                .orThrow();
        assertThat(ksa.code()).isEqualTo("KSA-SYSTEM");
        assertThat(ksa.countryPack()).isEqualTo("KSA");
        assertThat(ksa.rules()).hasSameSizeAs(eg.rules());
    }

    @Test
    void orbitBillPostsExpenseApAndReverseChargeWithTags() {
        String bill = "0190a000-0000-7000-8000-000000000001";
        List<LineDraft> lines = lines("BillApproved", """
                {"billId":"%s","number":"BILL-1","kind":"INVOICE","partyId":"0190a000-0000-7000-8000-0000000000aa",
                 "vendorInvoiceNumber":"ORB-1","billDate":"2026-11-06","dueDate":"2026-11-06","currency":"USD",
                 "apAccountKey":"ACCOUNTS_PAYABLE","openItemKey":"BILL:%s","totalMinor":100000,"payableMinor":100000,
                 "lines":[{"lineNo":1,"accountId":"0190a000-0000-7000-8000-0000000000bb","netMinor":100000,"vatMinor":0,
                   "rcVatMinor":14000,"taxCode":"EG-RC-14","vatTreatment":"REVERSE_CHARGE","costCenter":null}],
                 "advanceSettlement":null,"functionalCurrency":"EGP"}""".formatted(bill, bill));
        assertBalancedPerCurrency(lines);
        LineDraft ap = lines.stream().filter(l -> key(l).equals("ACCOUNTS_PAYABLE")).findFirst().orElseThrow();
        assertThat(ap.amountMinor()).isEqualTo(-100_000);
        assertThat(ap.currency()).isEqualTo("USD");
        assertThat(ap.openItemKey()).isEqualTo("BILL:" + bill);
        LineDraft rc = lines.stream().filter(l -> key(l).equals("INPUT_VAT_RC")).findFirst().orElseThrow();
        assertThat(rc.currency()).as("bill currency; the ledger converts at the document rate").isEqualTo("USD");
        assertThat(rc.amountMinor()).isEqualTo(14_000);
        assertThat(rc.taxRole()).isEqualTo("TAX");
        assertThat(rc.taxKey()).isEqualTo("BILL:" + bill);
        LineDraft expense = lines.getFirst();
        assertThat(expense.taxRole()).isEqualTo("BASE");
    }

    @Test
    void paymentReleaseSettlesBillsAtCarryingWithDiscountAndWithholding() {
        List<LineDraft> lines = lines("PaymentReleased", """
                {"paymentId":"0190a000-0000-7000-8000-000000000002","number":"PAY-1","kind":"SUPPLIER","method":"TRANSFER",
                 "partyId":"0190a000-0000-7000-8000-0000000000aa","runId":null,"runNumber":"RUN-EG01-2026-000001",
                 "currency":"EGP","grossMinor":1000000,"discountMinor":20000,"whtMinor":10000,"amountMinor":970000,
                 "moneyAccountId":null,"ledgerAccountId":"0190a000-0000-7000-8000-0000000000cc",
                 "inTransitKey":"PAY:RUN-EG01-2026-000001:PAY-1","releasedOn":"2026-12-02",
                 "allocations":[{"openItemKey":"BILL:0190a000-0000-7000-8000-000000000001","accountKey":"ACCOUNTS_PAYABLE",
                   "currency":"EGP","amountMinor":1000000,"discountMinor":20000,"whtMinor":10000,"whtBaseMinor":1000000,
                   "whtTaxCode":"EG-WHT-1","billId":"0190a000-0000-7000-8000-000000000001"}],"advanceKey":null}""");
        assertBalancedPerCurrency(lines);
        Map<String, Long> by = bySystemKey(lines);
        assertThat(by).containsEntry("ACCOUNTS_PAYABLE", 1_000_000L).containsEntry("PURCHASE_DISCOUNTS", -20_000L)
                .containsEntry("WHT_PAYABLE", -10_000L).containsEntry("PAYMENTS_IN_TRANSIT", -970_000L);
        assertThat(lines.getFirst().carrying()).isTrue();
        LineDraft wht = lines.stream().filter(l -> key(l).equals("WHT_PAYABLE")).findFirst().orElseThrow();
        assertThat(wht.taxCode()).isEqualTo("EG-WHT-1");
        assertThat(wht.taxKey()).isEqualTo("BILL:0190a000-0000-7000-8000-000000000001");
    }

    @Test
    void pendingVatOfACodedBankLineWaitsForItsEvidence() {
        for (String[] c : new String[][] {{"PENDING_EVIDENCE", "INPUT_VAT_PENDING", "INPUT_VAT"},
                {"RECOVERABLE", "INPUT_VAT", "INPUT_VAT_PENDING"}}) {
            List<LineDraft> lines = lines("BankLineCategorized", """
                    {"bankLineId":"0190a000-0000-7000-8000-000000000007","category":"CODED","amountMinor":-114000,
                     "currency":"EGP","ledgerAccountId":"0190a000-0000-7000-8000-0000000000cc",
                     "coding":{"partyId":null,"description":"Fuel","lines":[{"accountId":
                       "0190a000-0000-7000-8000-0000000000bb","netMinor":100000,"vatMinor":14000,"taxCode":"EG-VAT-14",
                       "vatTreatment":"%s"}]}}""".formatted(c[0]));
            assertBalancedPerCurrency(lines);
            assertThat(bySystemKey(lines)).as(c[0]).containsEntry(c[1], 14_000L).doesNotContainKey(c[2]);
        }
    }

    @Test
    void payrollSplitsIntoThreeLiabilities() {
        List<LineDraft> lines = lines("PayrollImported", """
                {"statementId":"0190a000-0000-7000-8000-000000000003","periodCode":"2026-11","periodEnd":"2026-11-30",
                 "payDate":"2026-11-27","currency":"EGP","grossMinor":10000000,"employeeSiMinor":1100000,
                 "employerSiMinor":1875000,"salaryTaxMinor":400000,"netMinor":8500000,
                 "costCenters":[{"costCenter":"OPS","grossMinor":6000000,"employerSiMinor":1125000},
                                {"costCenter":"ADMIN","grossMinor":4000000,"employerSiMinor":750000}]}""");
        assertBalancedPerCurrency(lines);
        assertThat(bySystemKey(lines)).containsEntry("SALARIES", 10_000_000L)
                .containsEntry("SOCIAL_INSURANCE_PAYABLE", -2_975_000L).containsEntry("PAYROLL_PAYABLE", -8_500_000L);
        assertThat(lines.stream().filter(l -> key(l).equals("SALARIES"))).hasSize(2);
    }

    @Test
    void refundReversesSalesVatAndRestocks() {
        List<LineDraft> lines = lines("RefundApproved", """
                {"refundId":"0190a000-0000-7000-8000-000000000004","number":"RF-1",
                 "orderId":"0190a000-0000-7000-8000-000000000005","orderNumber":"1001","shipmentId":null,
                 "method":"TRANSFER","creditAccountKey":"REFUNDS_PAYABLE",
                 "openItemKey":"REFUND:0190a000-0000-7000-8000-000000000005","totalMinor":114000,
                 "lines":[{"sku":"A","qty":1,"netMinor":100000,"vatMinor":14000,"taxCode":"EG-VAT-14","restock":true,
                   "costMinor":40000}],"shippingNetMinor":0,"shippingVatMinor":0}""");
        assertBalancedPerCurrency(lines);
        assertThat(bySystemKey(lines)).containsEntry("SALES_RETURNS", 100_000L).containsEntry("OUTPUT_VAT", 14_000L)
                .containsEntry("REFUNDS_PAYABLE", -114_000L).containsEntry("INVENTORY", 40_000L)
                .containsEntry("COGS", -40_000L);
    }

    @Test
    void manualJournalIsAnAdjustmentWithSignedLinesAndTags() {
        JsonNode payload = json("""
                {"approvalRequestId":"0190a000-0000-7000-8000-000000000006","documentDate":"2026-11-30",
                 "description":"Accrue audit fee","currency":"EGP","makerId":null,"approverId":null,
                 "lines":[{"accountCode":"6470","side":"DEBIT","amountMinor":500000,"description":"Audit",
                           "taxCode":"EG-VAT-14","taxRole":"BASE","taxKey":"MJ:2026-11"},
                          {"accountCode":"2400","side":"CREDIT","amountMinor":500000,"description":"Accrual"}]}""");
        Rule.LineRule rule = rule("ManualJournalApproved", payload);
        assertThat(rule.journalKind()).isEqualTo(JournalKind.ADJUSTMENT);
        List<LineDraft> lines = Evaluator.lines(rule, payload);
        assertThat(lines).extracting(LineDraft::amountMinor).containsExactlyInAnyOrder(500_000L, -500_000L);
        LineDraft debit = lines.stream().filter(l -> l.amountMinor() > 0).findFirst().orElseThrow();
        assertThat(debit.taxRole()).isEqualTo("BASE");
        assertThat(debit.taxKey()).isEqualTo("MJ:2026-11");
        assertThat(lines.stream().filter(l -> l.amountMinor() < 0).findFirst().orElseThrow().taxRole()).isNull();
    }

    @Test
    void fxRevaluationIsFunctionalOnlyAndVatReturnClearsBoxes() {
        List<LineDraft> fx = lines("FxRevalued", """
                {"periodCode":"2026-11","asOf":"2026-11-30","rateKind":"CLOSING","lines":[{"accountCode":"2110",
                 "accountSystemKey":"ACCOUNTS_PAYABLE","txnCurrency":"USD","txnBalanceMinor":-100000,
                 "bookedFunctionalMinor":-4800000,"rate":"49.5","fxRateId":null,"revaluedFunctionalMinor":-4950000,
                 "differenceMinor":-150000}]}""");
        assertThat(fx).allSatisfy(l -> {
            assertThat(l.kind()).isEqualTo(LineKind.REVALUATION);
            assertThat(l.amountMinor()).isZero();
        });
        assertThat(fx).extracting(LineDraft::functionalAmountMinor).containsExactly(-150_000L, 150_000L);
        List<LineDraft> vat = lines("VatReturnLocked", """
                {"returnId":"0190a000-0000-7000-8000-000000000007","periodCode":"2026-11","periodEnd":"2026-11-30",
                 "authorityPartyId":null,"authorityCode":"ETA","netMinor":900000,"openItemKey":"TAX:ETA:2026-11",
                 "snapshotSha256Hex":"x","lines":[{"accountCode":"2200","box":"O2","amountMinor":1400000},
                 {"accountCode":"1400","box":"I2","amountMinor":-500000}]}""");
        assertBalancedPerCurrency(vat);
        assertThat(bySystemKey(vat)).containsEntry("VAT_PAYABLE", -900_000L);
    }

    @Test
    void walletPayoutAndMarketplaceStatementsBalance() {
        assertBalancedPerCurrency(lines("WalletStatementVerified", """
                {"statementId":"0190a000-0000-7000-8000-000000000008","statementKey":"WAL:S1",
                 "providerPartyId":null,"providerCode":"WAL","statementDate":"2026-11-30","periodStart":"2026-11-01",
                 "periodEnd":"2026-11-30","openingMinor":0,"closingMinor":0,
                 "credits":[{"lineId":"a","kind":"COD_CREDIT","awb":"AWB1","amountMinor":100000}],
                 "fees":[{"lineId":"b","feeType":"SHIPPING_LABEL","feeAccountKey":"COURIER_FEES_DELIVERY","netMinor":5000,
                   "vatMinor":700}],
                 "payouts":[{"lineId":"c","payoutRef":"P1","payoutDate":"2026-11-30","amountMinor":94300}],
                 "carryForward":[],"deficitMinor":0}"""));
        assertBalancedPerCurrency(lines("PayoutVerified", """
                {"statementId":"0190a000-0000-7000-8000-000000000009","statementKey":"PSP:S1","providerPartyId":null,
                 "providerCode":"PSP","payoutRef":"PO1","statementDate":"2026-11-30","payoutDate":"2026-12-01",
                 "netMinor":95500,
                 "captures":[{"lineId":"a","transactionRef":"T1","orderId":null,"grossMinor":100000,"feeMinor":2500,
                   "feeVatMinor":350}],
                 "refunds":[],"chargebacks":[{"lineId":"b","caseRef":"C1","transactionRef":"T0","orderId":null,
                   "amountMinor":1500}],
                 "chargebackReversals":[],"chargebackFees":[{"lineId":"c","caseRef":"C1","orderId":null,"feeMinor":500,
                   "feeVatMinor":70}],"feeRefunds":[{"lineId":"d","reference":"R","feeMinor":400,"feeVatMinor":20}],
                 "carryForward":[]}"""));
        assertBalancedPerCurrency(lines("MarketplaceStatementVerified", """
                {"statementId":"0190a000-0000-7000-8000-00000000000a","statementKey":"SOUQ:S1","providerPartyId":null,
                 "providerCode":"SOUQ","statementDate":"2026-11-30","periodStart":"2026-11-01","periodEnd":"2026-11-30",
                 "payoutRef":"SOUQ-S1","netMinor":100000,
                 "sales":[{"lineId":"a","orderRef":"O1","lineNo":1,"sku":"A","qty":1,"grossMinor":114000,
                   "netMinor":100000,"vatMinor":14000,"taxCode":"EG-VAT-14","costMinor":40000}],
                 "returns":[],"reimbursements":[],"fees":[{"lineId":"b","orderRef":"O1","feeType":"COMMISSION",
                   "netMinor":10000,"vatMinor":1400}],"reserveHeld":[{"lineId":"c","amountMinor":2600}],
                 "reserveReleased":[],"carryForward":[]}"""));
    }

    @Test
    void parserChecksTheR2Members() {
        String base = """
                {"format":1,"code":"X","countryPack":"EG","purpose":"STANDARD","rules":[{"id":"r","event":"BillApproved",
                 "description":"d","lines":[%s,{"account":{"systemKey":"SALES"},"amount":{"const":-1}}]}]}""";
        assertThat(RulesetParser.parse(json(base.formatted(
                "{\"account\":{\"systemKey\":\"SALES\"},\"amount\":{\"const\":1},\"tax\":{\"role\":\"BASE\",\"key\":\"K:1\"}}")))
                .errors()).anySatisfy(e -> assertThat(e.message()).contains("taxCode"));
        assertThat(RulesetParser.parse(json(base.formatted(
                "{\"account\":{\"systemKey\":\"SALES\"},\"amount\":{\"signed\":{\"amount\":{\"const\":1},\"side\":{\"const\":\"UP\"}}}}")))
                .errors()).isNotEmpty();
        assertThat(RulesetParser.parse(json(base.formatted(
                "{\"account\":{\"systemKey\":\"SALES\"},\"amount\":{\"const\":1},\"functionalAmount\":\"CARRYING\"}")))
                .errors()).anySatisfy(e -> assertThat(e.message()).contains("CARRYING"));
    }

    // ------------------------------------------------------------------ helpers

    static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    static Rule.LineRule rule(String type, JsonNode payload) {
        List<Rule> rules = eg.rulesFor(type).stream().filter(r -> Evaluator.applies(r, payload)).toList();
        assertThat(rules).as(type + " applicable rules").hasSize(1);
        return (Rule.LineRule) rules.getFirst();
    }

    static List<LineDraft> lines(String type, String payloadJson) {
        JsonNode payload = json(payloadJson);
        return Evaluator.lines(rule(type, payload), payload);
    }

    static String key(LineDraft l) {
        return l.account() instanceof BySystemKey k ? k.systemKey() : l.account().toString();
    }

    static Map<String, Long> bySystemKey(List<LineDraft> lines) {
        Map<String, Long> out = new HashMap<>();
        for (LineDraft l : lines) {
            out.merge(key(l), l.amountMinor(), Long::sum);
        }
        return out;
    }

    /** Lines without a currency are in the functional currency (EGP here); each currency sums to zero. */
    static void assertBalancedPerCurrency(List<LineDraft> lines) {
        Map<String, Long> sums = new HashMap<>();
        for (LineDraft l : lines) {
            sums.merge(l.currency() == null ? "EGP" : l.currency(), l.amountMinor(), Long::sum);
        }
        assertThat(sums).allSatisfy((currency, sum) -> assertThat(sum).as(currency).isZero());
    }
}
