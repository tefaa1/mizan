package app.mizan.banking.internal;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankRuleState;
import app.mizan.banking.BankRuleView;
import app.mizan.banking.RuleDirection;
import app.mizan.banking.matching.LineView;
import app.mizan.banking.matching.TourWorld;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Bank rules on lines (docs/spec/banking.md 9): priority, tokens, prefixes, direction, OWN_TRANSFER reference. */
class RuleMatcherTest {

    static final UUID PCB = UUID.randomUUID();

    static BankRuleView rule(BankingSeedService.SeedRule seed, BankRuleState state) {
        return new BankRuleView(UUID.nameUUIDFromBytes(seed.code().getBytes()), UUID.randomUUID(), seed.code(), 1,
                seed.name(), state, seed.priority(), null, seed.direction(),
                RuleMatcher.normalizeTokens(seed.tokens()), seed.referencePrefix(), null, null, seed.category(),
                seed.transferPrefix(), UUID.randomUUID(), Instant.EPOCH, null, null, null, 1);
    }

    static List<BankRuleView> seedRules() {
        return BankingSeedService.SEED_RULES.stream().map(s -> rule(s, BankRuleState.ACTIVE)).toList();
    }

    static RuleMatcher.Line line(LineView l) {
        return new RuleMatcher.Line(PCB, l.amountMinor(), l.narration(), l.narrationNormalized(), l.reference());
    }

    @Test
    void theSeedRulesCategorizeTheTourLinesOfBothBanks() {
        Map<String, String> outcome = new HashMap<>();
        for (String account : List.of("PCB-EGP", "DTB-EGP")) {
            for (LineView l : TourWorld.lines(TourWorld.bank(account), account.startsWith("DTB"))) {
                RuleMatcher.match(line(l), seedRules(), true).ifPresent(m -> outcome.put(account + "#" + l.lineNo(),
                        m.category() + (m.categoryReference() == null ? "" : ":" + m.categoryReference())));
            }
        }
        assertThat(outcome).containsEntry("PCB-EGP#2", "SYSTEM_OF_RECORD")
                .containsEntry("PCB-EGP#3", "OWN_TRANSFER:XFER-20261112")
                .containsEntry("PCB-EGP#4", "BANK_CHARGES")
                .containsEntry("PCB-EGP#10", "BANK_CHARGES");
        assertThat(outcome.keySet().stream().filter(k -> k.startsWith("PCB"))).hasSize(4);
        assertThat(outcome.values().stream().filter(v -> v.equals("OWN_TRANSFER:XFER-20261112"))).hasSize(2);
        List<String> dtb = new ArrayList<>(outcome.keySet().stream().filter(k -> k.startsWith("DTB")).toList());
        assertThat(dtb).hasSize(2); // the XFER credit and the maintenance fee
    }

    @Test
    void systemOfRecordRulesApplyOnlyInFinanceOps() {
        LineView rent = TourWorld.lines(TourWorld.bank("PCB-EGP"), false).get(1);
        assertThat(RuleMatcher.match(line(rent), seedRules(), true)).map(RuleMatcher.Match::category)
                .contains(BankLineCategory.SYSTEM_OF_RECORD);
        assertThat(RuleMatcher.match(line(rent), seedRules(), false)).isEmpty();
    }

    @Test
    void draftAndSupersededRulesDoNothingAndPriorityDecides() {
        LineView charge = TourWorld.lines(TourWorld.bank("PCB-EGP"), false).get(3); // عمولة تحويل XFER-20261112
        List<BankRuleView> drafts = BankingSeedService.SEED_RULES.stream()
                .map(s -> rule(s, BankRuleState.DRAFT)).toList();
        assertThat(RuleMatcher.match(line(charge), drafts, true)).isEmpty();
        // charges (10) win over the own transfer (30) although both apply
        assertThat(RuleMatcher.match(line(charge), seedRules(), true)).map(RuleMatcher.Match::category)
                .contains(BankLineCategory.BANK_CHARGES);
        List<BankRuleView> transferOnly = seedRules().stream()
                .filter(r -> r.category() == BankLineCategory.OWN_TRANSFER).toList();
        assertThat(RuleMatcher.match(line(charge), transferOnly, true)).map(RuleMatcher.Match::categoryReference)
                .contains("XFER-20261112");
    }

    @Test
    void directionAmountRangeAndAccountNarrowARule() {
        BankRuleView charges = seedRules().getFirst();
        RuleMatcher.Line credit = new RuleMatcher.Line(PCB, 2_500, "عمولة تحويل", "عموله تحويل", null);
        assertThat(RuleMatcher.apply(charges, credit)).isEmpty();
        RuleMatcher.Line debit = new RuleMatcher.Line(PCB, -2_500, "عمولة تحويل", "عموله تحويل", null);
        assertThat(RuleMatcher.apply(charges, debit)).isPresent();
        BankRuleView capped = new BankRuleView(charges.id(), charges.entityId(), charges.code(), 2, charges.name(),
                BankRuleState.ACTIVE, 10, UUID.randomUUID(), RuleDirection.OUT, charges.narrationAny(), null, 100L,
                1_000L, BankLineCategory.BANK_CHARGES, null, charges.createdBy(), Instant.EPOCH, null, null, null, 1);
        assertThat(RuleMatcher.apply(capped, debit)).isEmpty(); // other account and above the range
    }

    @Test
    void tokensAreNormalizedAndDeduplicated() {
        assertThat(RuleMatcher.normalizeTokens(List.of("ACCOUNT MAINTENANCE FEE", "account maintenance fee", " ")))
                .hasSize(1);
        Optional<String> first = RuleMatcher.normalizeTokens(List.of("مصاريف إدارة حساب")).stream().findFirst();
        assertThat(first).isPresent();
        assertThat(first.get()).doesNotContain("إ");
    }
}
