package app.mizan.banking.ai;

import app.mizan.ai.AiPrompt;

import static app.mizan.banking.ai.MatchSuggestFixturesTest.none;
import static app.mizan.banking.ai.MatchSuggestFixturesTest.suggest;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ai.MaskTokens;
import app.mizan.ai.PiiDetector;
import app.mizan.banking.BankLineAiSuggestion.State;
import app.mizan.banking.ai.MatchSuggestions.LineSuggestion;
import app.mizan.banking.ai.MatchSuggestions.MatchType;
import app.mizan.banking.internal.SuggestionPort.Item;
import app.mizan.banking.internal.SuggestionPort.Line;
import app.mizan.banking.internal.SuggestionPort.Universe;
import app.mizan.banking.matching.TourWorld;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Period mentions, similarity, the finder and every validator reason of r3.md 5.2-5.4. */
class MatchSuggestionRulesTest {

    static final MatchType ALIAS = MatchType.COUNTERPARTY_ALIAS;
    static final MatchType BATCH = MatchType.NARRATION_REFERENCES_BATCH;
    static final LocalDate DAY = LocalDate.of(2026, 11, 24);

    @ParameterizedTest
    @CsvSource({
        "كشف 18-19 نوفمبر,          2026-11-18, 2026-11-19",
        "عن و٢٦-٣٠ نوفمبر,          2026-11-26, 2026-11-30",
        "من ۱ إلى ۳ أكتوبر 2025,     2025-10-01, 2025-10-03",
        "من 1 الى 3 اكتوبر,         2026-10-01, 2026-10-03",
        "NILE 3 to 9 Aug,           2026-08-03, 2026-08-09",
        "NILE 20–31 December,       2025-12-20, 2025-12-31"})
    void aPeriodMentionIsParsed(String text, LocalDate start, LocalDate end) {
        assertThat(PeriodMention.parse(text, DAY)).singleElement().satisfies(p -> {
            assertThat(p.start()).isEqualTo(start);
            assertThat(p.end()).isEqualTo(end);
        });
    }

    @ParameterizedTest
    @CsvSource({"30-31 نوفمبر", "19-18 نوفمبر", "NE-20261118", "18-19 نوفمبرات", "2026-11-18"})
    void otherTextIsNoPeriod(String text) {
        assertThat(PeriodMention.parse(text, DAY)).isEmpty();
    }

    @Test
    void wordSimilarityFollowsPgTrgm() {
        // select word_similarity('word', 'two words') -> 0.8 (pg_trgm documentation)
        assertThat(TrigramSimilarity.wordSimilarity("word", "two words")).isEqualTo(0.8);
        assertThat(TrigramSimilarity.wordSimilarity("نيل اكسبرس", "نايل إكسبريس للشحن")).isGreaterThan(0.35);
        assertThat(TrigramSimilarity.wordSimilarity("إيداع نقدي", "نايل إكسبريس")).isLessThan(0.35);
        assertThat(TrigramSimilarity.wordSimilarity("--", "x")).isZero();
    }

    @Test
    void theHeroBatchGetsTheTourVerdicts() {
        Leftovers batch = Batches.hero();
        SuggestionValidators.Result r = SuggestionValidators.check(MatchSuggestFixturesTest.heroAnswer(), batch);

        assertThat(r.verdicts()).extracting(SuggestionValidators.Verdict::state)
                .containsExactly(State.REJECTED, State.VALID, State.VALID, State.NONE);
        assertThat(r.verdicts().getFirst().reason()).isEqualTo("ambiguous_by_amount");
        assertThat(r.verdicts().getFirst().params()).containsEntry("solutions",
                List.of(List.of("NE-20261115"), List.of("NE-20261118")));
        assertThat(r.verdicts().get(1).items()).extracting(Item::statementRef).containsExactly("NE-20261101");
        assertThat(r.verdicts().get(2).items()).extracting(Item::statementRef)
                .containsExactly("NE-20261118", "NE-20261126");
        assertThat(r.proposals()).isEqualTo(3);
        assertThat(r.valid()).isEqualTo(2);
        // two solutions for December line 1 exist; only the narration decides (r3.md 5.8)
        Line december = batch.lines().get(2).line();
        assertThat(batch.balancingSets(december, TourWorld.party("NILE"))).hasSize(2);
        assertThat(batch.balancingSets(batch.lines().get(3).line(), TourWorld.party("NILE"))).isEmpty();
    }

    // --- one failing case per reason --------------------------------------------------------------------------------

    static final Item A = item("NILE", "NE-20261101", 1, 3, 100_00, 100_00);
    static final Item B = item("NILE", "NE-20261104", 4, 6, 250_00, 250_00);
    static final Item C = item("SWIFT", "SW-20261107", 7, 9, 150_00, 150_00);
    static final Item TWIN = item("NILE", "NE-20261110", 10, 12, 100_00, 100_00);
    static final Item PARTLY = item("NILE", "NE-20261113", 13, 15, 900_00, 400_00);

    @Test
    void everyReasonRejects() {
        reason("NILE NE-20261101", 100_00, List.of(A), suggest("L1", List.of("C9"), BATCH, "NE-20261101"),
                "unknown_candidate");
        reason("NILE NE-20261101", 100_00, List.of(A), suggest("L1", List.of(), BATCH, "NE-20261101"),
                "unknown_candidate");
        reason("NILE NE-20261101", 100_00, List.of(A), suggest("L1", List.of("C1", "C1"), BATCH, "NE-20261101"),
                "duplicate_candidate");
        reason("NE-20261101 SW-20261107", 250_00, List.of(A, C), suggest("L1", List.of("C1", "C2"), BATCH,
                "NE-20261101", "SW-20261107"), "mixed_providers");
        reason("NILE NE-20261101", 98_00, List.of(A), suggest("L1", List.of("C1"), BATCH, "NE-20261101"),
                "amount_mismatch");
        reason("NILE NE-20261101", 100_00, List.of(A), suggest("L1", List.of("C1"), BATCH, "NE-20261104"),
                "quote_not_found");
        reason("NILE NE-20261101 01012345678", 100_00, List.of(A), suggest("L1", List.of("C1"), BATCH, "«PHONE-1»"),
                "quote_contains_mask");
        reason("NILE EXPRESS", 100_00, List.of(A), suggest("L1", List.of("C1"), BATCH, "NILE EXPRESS"),
                "batch_not_named");
        reason("NE-20261101 / 10-12 نوفمبر", 100_00, List.of(A, TWIN), suggest("L1", List.of("C1"), BATCH,
                "NE-20261101"), "other_batch_named");
        reason("CASH DEPOSIT", 100_00, List.of(A), suggest("L1", List.of("C1"), ALIAS, "CASH DEPOSIT"),
                "alias_not_similar");
        for (String fragment : List.of("E", "N", "SIT")) {
            reason("CASH DEPOSIT NATIONWIDE", 100_00, List.of(A), suggest("L1", List.of("C1"), ALIAS, fragment),
                    "alias_not_similar");
        }
        reason("SENILEX REFUND", 100_00, List.of(A), suggest("L1", List.of("C1"), ALIAS, "NILE"),
                "alias_not_similar");
        reason("NILE EXPRESS NE-20261101", 250_00, List.of(A, B), suggest("L1", List.of("C2"), ALIAS,
                "NILE EXPRESS"), "other_batch_named");
        reason("NILE EXPRESS", 100_00, List.of(A, TWIN), suggest("L1", List.of("C1"), ALIAS, "NILE EXPRESS"),
                "ambiguous_by_amount");
        reason("NILE NE-20261113", 400_00, List.of(PARTLY), suggest("L1", List.of("C1"), BATCH, "NE-20261113"),
                "already_allocated");
    }

    private static void reason(String narration, long amount, List<Item> items, LineSuggestion answer,
            String expected) {
        SuggestionValidators.Result r = SuggestionValidators.check(new MatchSuggestions(List.of(answer)),
                batch(items, line(narration, amount)));
        assertThat(r.verdicts()).singleElement().satisfies(v -> {
            assertThat(v.state()).as(expected).isEqualTo(State.REJECTED);
            assertThat(v.reason()).isEqualTo(expected);
        });
    }

    @Test
    void aNamedPairAndAnAliasWithinToleranceAreValid() {
        Leftovers batch = batch(List.of(A, B), line("سداد NE20261101 و4-6 نوفمبر", 349_50));
        assertThat(SuggestionValidators.check(new MatchSuggestions(List.of(suggest("L1", List.of("C1", "C2"), BATCH,
                "NE20261101", "4-6 نوفمبر"))), batch).valid()).isEqualTo(1);
        batch = batch(List.of(A, B), line("NILE EXPRES", 100_00));
        assertThat(SuggestionValidators.check(new MatchSuggestions(List.of(suggest("L1", List.of("C1"), ALIAS,
                "NILE EXPRES"))), batch).valid()).isEqualTo(1);
    }

    @Test
    void aNumericStatementReferenceIsNotMaskedAndCanBeQuoted() {
        Item numeric = item("NILE", "2026112600", 1, 3, 100_00, 100_00);
        Leftovers batch = batch(List.of(numeric), line("NILE 2026112600 TEL 010 12345678", 100_00));
        AiPrompt prompt = MatchSuggestPrompt.build(batch);
        assertThat(batch.lines().getFirst().maskedNarration()).isEqualTo("NILE 2026112600 TEL «PHONE-1»");
        assertThat(new PiiDetector().scan(MaskTokens.strip(prompt.userContent()), prompt.references())).isEmpty();
        assertThat(SuggestionValidators.check(new MatchSuggestions(List.of(suggest("L1", List.of("C1"), BATCH,
                "2026112600"))), batch).valid()).isEqualTo(1);
    }

    @Test
    void suggestionsOfOneRunThatShareAnItemAllFail() {
        Leftovers batch = batch(List.of(A), line("NE-20261101 a", 100_00), line("NE-20261101 b", 100_00));
        SuggestionValidators.Result r = SuggestionValidators.check(new MatchSuggestions(List.of(
                suggest("L1", List.of("C1"), BATCH, "NE-20261101"), suggest("L2", List.of("C1"), BATCH, "NE-20261101"),
                none("L7"))), batch);
        assertThat(r.verdicts()).extracting(SuggestionValidators.Verdict::reason)
                .containsOnly("conflicting_suggestions");
        assertThat(r.unknownLines()).containsExactly("L7");
        assertThat(r.valid()).isZero();
    }

    @Test
    void theOfflineBaselineNeverSuggestsWhatTheValidatorsRefuse() {
        EvalFiles.items("dev").forEach((id, item) -> {
            Leftovers batch = Batches.evalItem(item);
            SuggestionValidators.Result r = SuggestionValidators.check(OfflineBaseline.answer(batch), batch);
            assertThat(r.verdicts()).as(id).noneMatch(v -> v.state() == State.REJECTED);
        });
    }

    @Test
    void thePromptHoldsNoPersonalValueAndNoId() {
        List<Leftovers> batches = new ArrayList<>(List.of(Batches.hero()));
        EvalFiles.items("dev").values().forEach(i -> batches.add(Batches.evalItem(i)));
        EvalFiles.items("heldout").values().forEach(i -> batches.add(Batches.evalItem(i)));
        for (Leftovers batch : batches) {
            String content = MatchSuggestPrompt.userContent(batch);
            assertThat(new PiiDetector().scan(MaskTokens.strip(content))).isEmpty();
            batch.lines().forEach(l -> assertThat(content).doesNotContain(l.line().id().toString()));
            batch.candidates().values().forEach(i -> assertThat(content).doesNotContain(i.partyId().toString()));
        }
        assertThat(MatchSuggestPrompt.build(batches.get(0)).system())
                .isEqualTo(MatchSuggestPrompt.build(batches.get(1)).system());
    }

    static Leftovers batch(List<Item> items, Line... lines) {
        return Leftovers.of(List.of(lines), new Universe(items, TourWorld.calendar(), TourWorld.tolerances()),
                Leftovers.Limits.DEFAULT);
    }

    static Line line(String narration, long amount) {
        return Batches.line(DAY, DAY, amount, narration);
    }

    static Item item(String provider, String ref, int from, int to, long balance, long available) {
        return new Item("REMITTANCE_IN_TRANSIT", "REMIT:" + provider + ":" + ref, TourWorld.party(provider), provider,
                provider.equals("NILE") ? "Nile Express" : "Swift Courier",
                provider.equals("NILE") ? "نايل إكسبريس" : "سويفت", List.of(), ref, LocalDate.of(2026, 11, from),
                LocalDate.of(2026, 11, to), LocalDate.of(2026, 11, to), balance, available);
    }
}
