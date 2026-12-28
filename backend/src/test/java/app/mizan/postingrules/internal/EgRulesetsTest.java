package app.mizan.postingrules.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.disputes.ClaimRecovered;
import app.mizan.disputes.RecoveryComponent;
import app.mizan.disputes.RecoveryKind;
import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.EgEventPayloads;
import app.mizan.ledger.GoLiveApproved;
import app.mizan.ledger.JournalComposer.BySystemKey;
import app.mizan.ledger.JournalComposer.LineDraft;
import app.mizan.ledger.OpenItemKeys;
import app.mizan.postingrules.internal.ast.Rule;
import app.mizan.postingrules.internal.ast.RulesetDef;
import app.mizan.settlement.FeeType;
import app.mizan.settlement.RemittanceVerified;
import app.mizan.settlement.StatementRevised;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The EG system ruleset and the OPENING ruleset (docs/spec/ledger.md 12.4, 12.5): both parse clean against the EG
 * chart, every SPEC 4.3 event type has a rule, and each rule turns the producers' own payload records into balanced
 * lines with the expected accounts and keys.
 */
class EgRulesetsTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static RulesetDef eg;
    static RulesetDef opening;
    static Set<String> chartKeys;

    @BeforeAll
    static void load() throws Exception {
        chartKeys = new HashSet<>();
        for (JsonNode a : read("ledger/chart-eg.json").path("accounts")) {
            if (a.hasNonNull("systemKey")) {
                chartKeys.add(a.get("systemKey").asString());
            }
        }
        eg = RulesetParser.parse(JdbcPostingRulesets.systemDefinition(JSON, "EG-SYSTEM"), chartKeys).orThrow();
        opening = RulesetParser.parse(read("postingrules/opening.json"), chartKeys).orThrow();
    }

    static JsonNode read(String resource) throws Exception {
        try (InputStream in = EgRulesetsTest.class.getClassLoader().getResourceAsStream(resource)) {
            return JSON.readTree(in);
        }
    }

    @Test
    void everyEventTypeHasExactlyOneRuleset() {
        for (String type : BusinessEventTypes.ALL) {
            RulesetDef def = BusinessEventTypes.GO_LIVE_APPROVED.equals(type) ? opening : eg;
            assertThat(def.rulesFor(type)).as(type).isNotEmpty();
        }
        assertThat(eg.code()).isEqualTo("EG-SYSTEM");
        assertThat(opening.code()).isEqualTo("OPENING");
    }

    @Test
    void orderDeliveredDebitsCashAtCourierAndCreditsSalesVatAndInventory() {
        UUID shipment = UUID.randomUUID();
        Map<String, Long> bySystemKey = bySystemKey(lines("OrderDelivered", EgEventPayloads.DEFAULT.orderDelivered(shipment)));
        assertThat(bySystemKey).containsEntry("CASH_AT_COURIER", 119_000L)
                .containsEntry("SALES", -100_000L)
                .containsEntry("SHIPPING_INCOME", -4_300L)
                .containsEntry("OUTPUT_VAT", -14_700L)
                .containsEntry("COGS", 60_000L)
                .containsEntry("INVENTORY", -60_000L)
                .doesNotContainKey("CUSTOMER_DEPOSITS");
        LineDraft cash = lines("OrderDelivered", EgEventPayloads.DEFAULT.orderDelivered(shipment)).stream()
                .filter(l -> ((BySystemKey) l.account()).systemKey().equals("CASH_AT_COURIER")).findFirst()
                .orElseThrow();
        assertThat(cash.openItemKey()).isEqualTo(OpenItemKeys.shipment(EgEventPayloads.AWB));
        assertThat(cash.partyId()).isEqualTo(EgEventPayloads.SWIFT);
    }

    @Test
    void everyCommerceRuleBalances() {
        UUID s = UUID.randomUUID();
        assertBalanced("PartialDelivery", EgEventPayloads.DEFAULT.partialDelivery(s, "SWF1"));
        assertBalanced("RefusalFeeCollected", EgEventPayloads.DEFAULT.refusalFee(s, "SWF1"));
        assertBalanced("ExchangeDelivered", EgEventPayloads.DEFAULT.exchange(s, "SWF1"));
        assertBalanced("ReturnPickupRefundPaidByCourier", EgEventPayloads.DEFAULT.returnRefund(s, "SWF1"));
        assertBalanced("CashCollected", EgEventPayloads.DEFAULT.cashCollected(s, "SWF1"));
        Map<String, Long> refund = bySystemKey(lines("ReturnPickupRefundPaidByCourier",
                EgEventPayloads.DEFAULT.returnRefund(s, "SWF1")));
        assertThat(refund).containsEntry("CASH_AT_COURIER", -57_000L).containsEntry("SALES_RETURNS", 50_000L);
    }

    @Test
    void remittanceClearsShipmentsOpensTheRemittanceAndPendingInputVat() {
        var payload = EgEventPayloads.DEFAULT.remittance("SWIFT:SWF-2026-11", List.of("SWF1", "SWF2"),
                List.of(119_000L, 57_000L), List.of());
        List<LineDraft> lines = lines("RemittanceVerified", payload);
        assertThat(sum(lines)).isZero();
        Map<String, Long> by = bySystemKey(lines);
        assertThat(by).containsEntry("REMITTANCE_IN_TRANSIT", 176_000L - 6_840L)
                .containsEntry("COURIER_FEES_DELIVERY", 6_000L)
                .containsEntry("INPUT_VAT_PENDING", 840L)
                .containsEntry("CASH_AT_COURIER", -176_000L);
        LineDraft remit = find(lines, "REMITTANCE_IN_TRANSIT");
        assertThat(remit.openItemKey()).isEqualTo("REMIT:SWIFT:SWF-2026-11");
        LineDraft vat = find(lines, "INPUT_VAT_PENDING");
        assertThat(vat.openItemKey()).isEqualTo("FEEINV:SWIFT:2026-11");
        assertThat(vat.overflow().account()).isEqualTo(new BySystemKey("INPUT_VAT"));
        LineDraft cash = lines.stream().filter(l -> "SHIPMENT:SWF1".equals(l.openItemKey())).findFirst().orElseThrow();
        assertThat(cash.overflow().openItemKey()).isEqualTo("OVERPAY:SWIFT:SWF-2026-11");
    }

    @Test
    void aNegativeNetOpensAProviderPayable() {
        var payload = EgEventPayloads.DEFAULT.remittance("SWIFT:SWF-NEG", List.of("SWF9"), List.of(0L), List.of());
        Map<String, Long> by = bySystemKey(lines("RemittanceVerified", payload));
        assertThat(by).containsEntry("PROVIDER_PAYABLE", -3_420L).doesNotContainKey("REMITTANCE_IN_TRANSIT");
    }

    @Test
    void statementRevisionsBranchOnBankedAndSign() {
        assertThat(bySystemKey(lines("StatementRevised", EgEventPayloads.DEFAULT.revised("SWIFT:R1", false, "SWF1", 5_000))))
                .containsEntry("REMITTANCE_IN_TRANSIT", 5_000L).containsEntry("CASH_AT_COURIER", -5_000L);
        List<LineDraft> lowered = lines("StatementRevised", EgEventPayloads.DEFAULT.revised("SWIFT:R1", false, "SWF1", -5_000));
        assertThat(find(lowered, "REMITTANCE_IN_TRANSIT").overflow().openItemKey()).isEqualTo("PROVIDER_AP:SWIFT:R1");
        assertThat(bySystemKey(lines("StatementRevised", EgEventPayloads.DEFAULT.revised("SWIFT:R1", true, "SWF1", -5_000))))
                .containsEntry("PROVIDER_PAYABLE", -5_000L).containsEntry("CASH_AT_COURIER", 5_000L);
    }

    @Test
    void bankingRules() {
        UUID ledgerAccount = UUID.randomUUID();
        List<LineDraft> matched = lines("BankLineMatched", EgEventPayloads.DEFAULT.bankMatched(UUID.randomUUID(),
                ledgerAccount, "REMIT:SWIFT:SWF-2026-11", 169_160, -40));
        assertThat(sum(matched)).isZero();
        assertThat(matched).anySatisfy(l -> assertThat(l.amountMinor()).isEqualTo(169_160));
        assertThat(bySystemKey(matched)).containsEntry("REMITTANCE_IN_TRANSIT", -169_200L)
                .containsEntry("BANK_CHARGES", 40L);
        assertBalanced("BankLineCategorized", EgEventPayloads.DEFAULT.bankCharges(ledgerAccount));
        Rule reverse = eg.rulesFor("BankMatchReversed").getFirst();
        assertThat(reverse).isInstanceOf(Rule.ReverseRule.class);
        UUID group = UUID.randomUUID();
        assertThat(Evaluator.render(((Rule.ReverseRule) reverse).eventKey(),
                JSON.valueToTree(EgEventPayloads.DEFAULT.bankMatchReversed(group)))).isEqualTo("BankLineMatched:" + group);
    }

    @Test
    void claimRecoveryAndWriteOffs() {
        List<LineDraft> recovered = lines("ClaimRecovered",
                EgEventPayloads.DEFAULT.claimRecovered("REMIT:SWIFT:CN-7", "SWF1", "SWF2"));
        assertThat(sum(recovered)).isZero();
        assertThat(bySystemKey(recovered)).containsEntry("CASH_AT_COURIER", -40_000L)
                .containsEntry("COURIER_FEES_DELIVERY", -3_000L).containsEntry("INPUT_VAT_PENDING", -420L);
        assertThat(recovered).anySatisfy(l -> {
            assertThat(l.openItemKey()).isEqualTo("REMIT:SWIFT:CN-7");
            assertThat(l.amountMinor()).isEqualTo(43_420L);
        });
        assertThat(bySystemKey(lines("WriteOffApproved", EgEventPayloads.DEFAULT.writeOffCod("SWF1", 1_000))))
                .containsEntry("COD_LOSSES", 1_000L).containsEntry("CASH_AT_COURIER", -1_000L);
        // fix M2: the COD write-off can never fail on an item the courier closed meanwhile
        assertThat(find(lines("WriteOffApproved", EgEventPayloads.DEFAULT.writeOffCod("SWF1", 1_000)),
                "CASH_AT_COURIER").overflow().account()).isEqualTo(new BySystemKey("SUSPENSE"));
        assertThat(lines("WriteOffApproved", EgEventPayloads.DEFAULT.writeOffFee("SWF1"))).isEmpty();
    }

    /** Fix M5: fee VAT refunds and revisions credit the pending VAT of the fee invoice they correct. */
    @Test
    void feeVatCorrectionsCreditTheMonthOfTheFeeInvoiceTheyCorrect() {
        // a December credit note for an overcharged November fee
        ClaimRecovered december = new ClaimRecovered(UUID.randomUUID(), UUID.randomUUID(), "SWIFT",
                RecoveryKind.CREDIT_NOTE, LocalDate.of(2026, 12, 3), "REMIT:SWIFT:CN-9", List.of(
                new ClaimRecovered.Allocation(UUID.randomUUID(), "SWF2", RecoveryComponent.FEE, "DELIVERY", 3_420,
                        420, LocalDate.of(2026, 11, 26))), "EGP");
        LineDraft vat = find(lines("ClaimRecovered", december), "INPUT_VAT_PENDING");
        assertThat(vat.openItemKey()).isEqualTo("FEEINV:SWIFT:2026-11");
        assertThat(vat.amountMinor()).isEqualTo(-420L);
        // a December revision of the November statement
        StatementRevised revised = new StatementRevised(UUID.randomUUID(), "SWIFT:SWF-2026-11", UUID.randomUUID(),
                false, List.of(new RemittanceVerified.Line("SWF1", null, 0,
                List.of(new RemittanceVerified.Fee(FeeType.DELIVERY, -1_000, -140)))), 1_140, UUID.randomUUID(),
                "SWIFT", LocalDate.of(2026, 12, 4), List.of(), "EGP", LocalDate.of(2026, 11, 28));
        assertThat(find(lines("StatementRevised", revised), "INPUT_VAT_PENDING").openItemKey())
                .isEqualTo("FEEINV:SWIFT:2026-11");
        assertThatThrownBy(() -> new ClaimRecovered.Allocation(UUID.randomUUID(), "SWF2", RecoveryComponent.FEE,
                "DELIVERY", 3_420, 420)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void openingRulePostsTheFrozenLinesAndOffsetsTheRest() {
        GoLiveApproved approved = new GoLiveApproved(UUID.randomUUID(), LocalDate.of(2026, 11, 1), List.of(
                new GoLiveApproved.Line("1200", "SHIPMENT:SWF1", UUID.randomUUID(), 10_000, "AWB SWF1",
                        LocalDate.of(2026, 10, 20)),
                new GoLiveApproved.Line("1110", null, null, 5_000, "Opening balance 1110", null),
                new GoLiveApproved.Line("3900", null, null, -14_000, "Opening balance 3900", null)));
        List<LineDraft> lines = Evaluator.lines((Rule.LineRule) opening.rulesFor("GoLiveApproved").getFirst(),
                JSON.valueToTree(approved));
        assertThat(sum(lines)).isZero();
        assertThat(lines).anySatisfy(l -> {
            assertThat(l.openItemKey()).isEqualTo("SHIPMENT:SWF1");
            assertThat(l.itemOpenedOn()).isEqualTo(LocalDate.of(2026, 10, 20));
        });
        assertThat(bySystemKey(lines)).containsEntry("OPENING_BALANCE_CLEARING", -1_000L);
    }

    @Test
    void parserRejectsUnknownMembersEventsAndKeys() {
        var bad = JSON.readTree("""
                {"format": 1, "code": "BAD", "countryPack": "EG", "purpose": "STANDARD", "extra": 1,
                 "rules": [{"id": "r", "event": "NoSuchEvent", "lines": [
                   {"account": {"systemKey": "NOPE"}, "amount": {"path": "a"}, "key": "WHAT:{a}"},
                   {"account": {"systemKey": "SUSPENSE"}, "amount": {"path": "a"}, "overflow": {"account": {"systemKey": "SUSPENSE"}}}
                 ]}]}
                """);
        RulesetParser.Result result = RulesetParser.parse(bad, chartKeys);
        assertThat(result.ok()).isFalse();
        String errors = result.errors().toString();
        assertThat(errors).contains("extra").contains("NoSuchEvent").contains("NOPE").contains("known prefix").contains("overflow needs a key");
        assertThat(result.errors().size()).isGreaterThanOrEqualTo(4);
        assertThatThrownBy(result::orThrow).isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ helpers

    static List<LineDraft> lines(String eventType, Object payloadRecord) {
        JsonNode payload = JSON.valueToTree(payloadRecord);
        List<Rule> rules = eg.rulesFor(eventType).stream().filter(r -> Evaluator.applies(r, payload)).toList();
        assertThat(rules).as(eventType + " applicable rules").hasSize(1);
        return Evaluator.lines((Rule.LineRule) rules.getFirst(), payload);
    }

    static void assertBalanced(String eventType, Object payload) {
        List<LineDraft> lines = lines(eventType, payload);
        assertThat(lines).as(eventType).hasSizeGreaterThanOrEqualTo(2);
        assertThat(sum(lines)).as(eventType + " balance").isZero();
    }

    static long sum(List<LineDraft> lines) {
        return lines.stream().mapToLong(LineDraft::amountMinor).sum();
    }

    static LineDraft find(List<LineDraft> lines, String systemKey) {
        return lines.stream().filter(l -> l.account() instanceof BySystemKey k && k.systemKey().equals(systemKey))
                .findFirst().orElseThrow(() -> new AssertionError("no line on " + systemKey + " in " + lines));
    }

    static Map<String, Long> bySystemKey(List<LineDraft> lines) {
        Map<String, Long> out = new HashMap<>();
        for (LineDraft l : lines) {
            String key = l.account() instanceof BySystemKey k ? k.systemKey() : l.account().toString();
            out.merge(key, l.amountMinor(), Long::sum);
        }
        return out;
    }
}
