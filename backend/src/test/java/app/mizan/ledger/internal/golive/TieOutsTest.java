package app.mizan.ledger.internal.golive;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.GoLiveApproved;
import app.mizan.ledger.web.TieOutCheckDto;
import app.mizan.ledger.web.TieOutKind;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The go-live tie-outs on the generator's go-live files (GeneratorConfig default seed, planted case GO_LIVE_TIE_OUT):
 * the story passes every check with zero differences, and each kind turns red on its own broken file.
 */
class TieOutsTest {

    static GeneratedWorld.GoLive story;
    static List<GoLiveData.ChartAccount> chart;

    @BeforeAll
    static void load() throws Exception {
        story = WorldGenerator.generate(GeneratorConfig.defaults()).goLive();
        chart = new ArrayList<>();
        try (InputStream in = TieOutsTest.class.getClassLoader().getResourceAsStream("ledger/chart-eg.json")) {
            for (JsonNode a : JsonMapper.builder().build().readTree(in).path("accounts")) {
                chart.add(new GoLiveData.ChartAccount(UUID.nameUUIDFromBytes(a.path("code").asString().getBytes()),
                        a.path("code").asString(), a.hasNonNull("systemKey") ? a.get("systemKey").asString() : null,
                        a.path("normalSide").asString(), a.path("control").asBoolean(),
                        a.path("postable").asBoolean(), true));
            }
        }
    }

    /** The generator's go-live files as the reader would load them. */
    static GoLiveData data(GeneratedWorld.GoLive g, UnaryOperator<List<GoLiveData.ItemLine>> items) {
        List<GoLiveData.TbLine> tb = g.trialBalance().stream()
                .map(l -> new GoLiveData.TbLine(l.accountCode(), l.accountName(), l.debitMinor() - l.creditMinor(),
                        "EGP")).toList();
        List<GoLiveData.ItemLine> lines = new ArrayList<>();
        g.pendingCod().forEach(p -> lines.add(new GoLiveData.ItemLine("PENDING_COD", p.accountCode(),
                p.openItemKey(), p.providerCode(), null, p.codMinor(), "EGP", "AWB " + p.awb(), p.deliveredOn(),
                p.awb(), null)));
        g.remittancesInTransit().forEach(r -> lines.add(new GoLiveData.ItemLine("REMITTANCE_IN_TRANSIT",
                r.accountCode(), r.openItemKey(), r.providerCode(), null, r.netMinor(), "EGP", r.statementRef(),
                r.statementDate(), null, null)));
        g.bankBalances().forEach(b -> lines.add(new GoLiveData.ItemLine("BANK_BALANCE", b.accountCode(), null, null,
                null, b.balanceMinor(), "EGP", b.moneyAccountCode(), b.balanceDate(), null, b.moneyAccountCode())));
        List<GoLiveData.MoneyAccount> money = g.bankBalances().stream()
                .map(b -> new GoLiveData.MoneyAccount(b.moneyAccountCode(),
                        UUID.nameUUIDFromBytes(b.accountCode().getBytes()), b.balanceMinor())).toList();
        List<GoLiveData.File> files = List.of(
                new GoLiveData.File(UUID.randomUUID(), null, "OPENING_TB", "opening-tb.csv", "TB", 1, tb.size(), null,
                        null),
                new GoLiveData.File(UUID.randomUUID(), null, "OPENING_ITEMS", "opening-items.csv", "ITEMS", 1,
                        lines.size(), null, null));
        List<String> unknown = List.of();
        return new GoLiveData(UUID.randomUUID(), "EGP", g.cutOverDate(), files, tb, items.apply(lines), chart, money,
                true, true, unknown);
    }

    @Test
    void theStoryPassesEveryCheckWithZeroDifferences() {
        List<TieOutCheckDto> checks = TieOuts.run(data(story, l -> l));
        assertThat(checks).isNotEmpty();
        assertThat(checks).allSatisfy(c -> {
            assertThat(c.passed()).as(c.checkId() + ": " + c.message()).isTrue();
            assertThat(c.differenceMinor()).as(c.checkId()).isZero();
        });
        assertThat(TieOuts.passed(checks)).isTrue();
        Map<String, TieOutCheckDto> byId = checks.stream().collect(Collectors.toMap(TieOutCheckDto::checkId, c -> c));
        long pendingSum = story.pendingCod().stream().mapToLong(GeneratedWorld.PendingCodItem::codMinor).sum();
        assertThat(byId.get("CONTROL_ACCOUNT_ITEMS:1200").actualMinor()).isEqualTo(pendingSum).isEqualTo(9_253_990L);
        assertThat(byId.get("CONTROL_ACCOUNT_ITEMS:1210").actualMinor()).isEqualTo(8_117_143L);
        assertThat(byId).containsKeys("TRIAL_BALANCE_BALANCED", "ITEM_KEYS_VALID", "SHIPMENT_KNOWN",
                "ACCOUNT_IN_CHART:3900");
        assertThat(checks.stream().filter(c -> c.kind() == TieOutKind.MONEY_ACCOUNT_BALANCE)).hasSize(4);
    }

    @Test
    void theFrozenLinesBalanceAndCarryOneLinePerItem() {
        List<GoLiveApproved.Line> lines = TieOuts.freeze(data(story, l -> l));
        assertThat(lines.stream().mapToLong(GoLiveApproved.Line::amountMinor).sum()).isZero();
        assertThat(lines.stream().filter(l -> l.openItemKey() != null && l.openItemKey().startsWith("SHIPMENT:")))
                .hasSize(story.pendingCod().size()).hasSize(151);
        assertThat(lines).anySatisfy(l -> {
            assertThat(l.openItemKey()).isEqualTo("REMIT:SWIFT:SWF-2026-09");
            assertThat(l.amountMinor()).isEqualTo(8_117_143L);
        });
        assertThat(lines).anySatisfy(l -> {
            assertThat(l.accountCode()).isEqualTo("1110");
            assertThat(l.amountMinor()).isEqualTo(38_002_509L);
        });
        assertThat(lines).anySatisfy(l -> {
            assertThat(l.accountCode()).isEqualTo("3900");
            assertThat(l.amountMinor()).isEqualTo(-68_813_877L);
        });
        assertThat(lines).noneMatch(l -> l.amountMinor() == 0);
    }

    @Test
    void aMissingParcelBreaksTheControlAccountTieOut() {
        List<TieOutCheckDto> checks = TieOuts.run(data(story, l -> l.subList(1, l.size())));
        TieOutCheckDto control = checks.stream().filter(c -> c.checkId().equals("CONTROL_ACCOUNT_ITEMS:1200"))
                .findFirst().orElseThrow();
        assertThat(control.passed()).isFalse();
        assertThat(control.differenceMinor()).isEqualTo(story.pendingCod().getFirst().codMinor());
        assertThat(TieOuts.passed(checks)).isFalse();
    }

    @Test
    void anUnbalancedTrialBalanceFails() {
        GoLiveData good = data(story, l -> l);
        List<GoLiveData.TbLine> tb = new ArrayList<>(good.trialBalance());
        tb.add(new GoLiveData.TbLine("3900", "extra", -100, "EGP"));
        GoLiveData bad = new GoLiveData(good.entityId(), "EGP", good.cutOverDate(), good.files(), tb, good.items(),
                good.chart(), good.moneyAccounts(), true, true, List.of());
        TieOutCheckDto check = TieOuts.run(bad).stream()
                .filter(c -> c.kind() == TieOutKind.TRIAL_BALANCE_BALANCED).findFirst().orElseThrow();
        assertThat(check.passed()).isFalse();
        assertThat(check.differenceMinor()).isEqualTo(-100);
    }

    @Test
    void duplicateKeysUnknownAccountsWrongSidesAndUnknownShipments() {
        GoLiveData good = data(story, l -> l);
        List<GoLiveData.ItemLine> items = new ArrayList<>(good.items());
        items.add(items.getFirst());
        items.add(new GoLiveData.ItemLine("PENDING_COD", "9999", "SHIPMENT:X1", "SWIFT", null, 5, "EGP", "x", null,
                "X1", null));
        items.add(new GoLiveData.ItemLine("PROVIDER_PAYABLE", "2100", "PROVIDER_AP:SWIFT:S1", "SWIFT", null, 5,
                "EGP", "S1", null, null, null));
        GoLiveData bad = new GoLiveData(good.entityId(), "EGP", good.cutOverDate(), good.files(),
                good.trialBalance(), items, good.chart(), good.moneyAccounts(), true, true, List.of("X1"));
        Map<String, TieOutCheckDto> byId = TieOuts.run(bad).stream()
                .collect(Collectors.toMap(TieOutCheckDto::checkId, c -> c));
        assertThat(byId.get("ITEM_KEYS_VALID").passed()).isFalse();
        assertThat(byId.get("ITEM_KEYS_VALID").message()).contains("twice").contains("PROVIDER_AP:SWIFT:S1");
        assertThat(byId.get("ACCOUNT_IN_CHART:9999").passed()).isFalse();
        assertThat(byId.get("SHIPMENT_KNOWN").passed()).isFalse();
        assertThat(byId.get("SHIPMENT_KNOWN").blocking()).isFalse();
        assertThat(byId.get("SHIPMENT_KNOWN").message()).contains("X1");
    }

    @Test
    void aBankBalanceDifferentFromTheTrialBalanceFails() {
        GoLiveData good = data(story, l -> l.stream().map(i -> "BANK_BALANCE".equals(i.lineType())
                ? new GoLiveData.ItemLine(i.lineType(), i.accountCode(), null, null, null, i.amountMinor() + 1, "EGP",
                        i.reference(), i.openedOn(), null, i.moneyAccountCode()) : i).toList());
        assertThat(TieOuts.run(good).stream()
                .filter(c -> c.checkId().startsWith("MONEY_ACCOUNT_BALANCE:")).toList())
                .isNotEmpty().allSatisfy(c -> assertThat(c.passed()).isFalse());
    }
}
