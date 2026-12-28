package app.mizan.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.intake.internal.template.TemplateState;
import app.mizan.platform.audit.Actor;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * The state machines of import files, statements and templates (docs/spec/intake.md section 4): every transition, and
 * the R1 demo tour replayed through them (docs/spec/generator.md section 2).
 */
class IntakeStateMachinesTest {

    @Test
    void importFileTransitionsAreExactlyTheDocumentedOnes() {
        assertThat(table(ImportFileState.values(), ImportFileState::next)).isEqualTo(Map.of(
                ImportFileState.UPLOADED, Set.of(ImportFileState.SCANNED, ImportFileState.REJECTED),
                ImportFileState.SCANNED, Set.of(ImportFileState.TEMPLATE_FOUND, ImportFileState.NEEDS_MAPPING,
                        ImportFileState.REJECTED),
                ImportFileState.NEEDS_MAPPING, Set.of(ImportFileState.TEMPLATE_FOUND),
                ImportFileState.TEMPLATE_FOUND, Set.of(ImportFileState.PARSED),
                ImportFileState.PARSED, Set.of(ImportFileState.VERIFIED, ImportFileState.UNVERIFIED,
                        ImportFileState.REJECTED),
                ImportFileState.VERIFIED, Set.of(ImportFileState.PUBLISHED, ImportFileState.REJECTED),
                ImportFileState.UNVERIFIED, Set.of(ImportFileState.PUBLISHED, ImportFileState.REJECTED),
                ImportFileState.REJECTED, Set.of(),
                ImportFileState.PUBLISHED, Set.of()));
        assertThat(EnumSet.allOf(ImportFileState.class)).allMatch(s -> s.isFinal() == s.next().isEmpty());
        assertThat(reachable(ImportFileState.UPLOADED, ImportFileState::next))
                .containsExactlyInAnyOrder(ImportFileState.values());
    }

    @Test
    void statementTransitionsAreExactlyTheDocumentedOnes() {
        assertThat(table(StatementState.values(), StatementState::next)).isEqualTo(Map.of(
                StatementState.PENDING, Set.of(StatementState.PUBLISHED, StatementState.REJECTED),
                StatementState.PUBLISHED, Set.of(StatementState.MATCHED, StatementState.POSTED,
                        StatementState.DOES_NOT_FOOT, StatementState.SUPERSEDED),
                StatementState.MATCHED, Set.of(StatementState.POSTED, StatementState.DOES_NOT_FOOT,
                        StatementState.CLOSED, StatementState.SUPERSEDED),
                StatementState.POSTED, Set.of(StatementState.BANKED, StatementState.CLOSED, StatementState.SUPERSEDED),
                StatementState.BANKED, Set.of(StatementState.POSTED, StatementState.CLOSED, StatementState.SUPERSEDED),
                StatementState.DOES_NOT_FOOT, Set.of(StatementState.MATCHED, StatementState.POSTED,
                        StatementState.SUPERSEDED),
                StatementState.CLOSED, Set.of(StatementState.SUPERSEDED),
                StatementState.SUPERSEDED, Set.of(),
                StatementState.REJECTED, Set.of()));
        assertThat(reachable(StatementState.PENDING, StatementState::next))
                .containsExactlyInAnyOrder(StatementState.values());
        // Intake publishes (PENDING -> PUBLISHED / REJECTED); consumers move published statements only.
        assertThat(StatementState.PENDING.canBeMovedByConsumerTo(StatementState.PUBLISHED)).isFalse();
        assertThat(StatementState.PUBLISHED.canBeMovedByConsumerTo(StatementState.MATCHED)).isTrue();
        assertThat(EnumSet.complementOf(EnumSet.of(StatementState.PENDING, StatementState.REJECTED)))
                .allMatch(StatementState::isPublished);
        assertThat(EnumSet.allOf(StatementState.class).stream().filter(StatementState::revisionNeedsApproval))
                .containsExactlyInAnyOrder(StatementState.BANKED, StatementState.CLOSED);
    }

    @Test
    void templateTransitionsAreExactlyTheDocumentedOnes() {
        assertThat(table(TemplateState.values(), TemplateState::next)).isEqualTo(Map.of(
                TemplateState.DRAFT, Set.of(TemplateState.ACTIVE, TemplateState.RETIRED),
                TemplateState.ACTIVE, Set.of(TemplateState.SUSPENDED, TemplateState.RETIRED),
                TemplateState.SUSPENDED, Set.of(TemplateState.ACTIVE, TemplateState.RETIRED),
                TemplateState.RETIRED, Set.of()));
    }

    /** Tour steps 1-2: Swift October CSV with an ACTIVE template, footer totals match, published and settled. */
    @Test
    void tourSwiftOctoberIsVerifiedByItsFooterAndSettled() {
        replay(ImportFileState::canMoveTo, ImportFileState.UPLOADED, ImportFileState.SCANNED,
                ImportFileState.TEMPLATE_FOUND, ImportFileState.PARSED, ImportFileState.VERIFIED,
                ImportFileState.PUBLISHED);
        replay(StatementState::canMoveTo, StatementState.PENDING, StatementState.PUBLISHED, StatementState.MATCHED,
                StatementState.POSTED, StatementState.BANKED, StatementState.CLOSED);
        consumerMoves(StatementState.PUBLISHED, StatementState.MATCHED, StatementState.POSTED, StatementState.BANKED,
                StatementState.CLOSED);
    }

    /** Tour step 6: Nile's new layout matches no template, is mapped, the DRAFT is activated and the file continues. */
    @Test
    void tourNileNewLayoutNeedsMappingThenPublishes() {
        replay(ImportFileState::canMoveTo, ImportFileState.UPLOADED, ImportFileState.SCANNED,
                ImportFileState.NEEDS_MAPPING, ImportFileState.TEMPLATE_FOUND, ImportFileState.PARSED,
                ImportFileState.VERIFIED, ImportFileState.PUBLISHED);
        // The family's version 1 is retired when version 2 (the mapper's DRAFT) is activated.
        replay(TemplateState::canMoveTo, TemplateState.ACTIVE, TemplateState.RETIRED);
        replay(TemplateState::canMoveTo, TemplateState.DRAFT, TemplateState.ACTIVE);
    }

    /**
     * Tour step 7: Swift re-issues October (rev2, 16 Nov) before revision 1 is banked. Revision 2 publishes without an
     * approval; settlement posts the difference and asks intake to supersede revision 1; the 19 Nov PCB credit (step 8)
     * banks revision 2.
     */
    @Test
    void tourSwiftRevisionTwoSupersedesThePostedRevisionOne() {
        assertThat(StatementState.POSTED.revisionNeedsApproval()).isFalse();
        replay(ImportFileState::canMoveTo, ImportFileState.UPLOADED, ImportFileState.SCANNED,
                ImportFileState.TEMPLATE_FOUND, ImportFileState.PARSED, ImportFileState.VERIFIED,
                ImportFileState.PUBLISHED);
        consumerMoves(StatementState.PUBLISHED, StatementState.MATCHED, StatementState.POSTED);
        consumerMoves(StatementState.POSTED, StatementState.SUPERSEDED);
        consumerMoves(StatementState.POSTED, StatementState.BANKED);
    }

    /** A re-issue of a BANKED statement waits (PENDING) for a STATEMENT_REVISION approval; a refusal rejects it. */
    @Test
    void aRevisionOfABankedStatementWaitsForApproval() {
        assertThat(StatementState.BANKED.revisionNeedsApproval()).isTrue();
        replay(StatementState::canMoveTo, StatementState.PENDING, StatementState.PUBLISHED);
        consumerMoves(StatementState.BANKED, StatementState.SUPERSEDED);
        replay(StatementState::canMoveTo, StatementState.PENDING, StatementState.REJECTED);
        replay(ImportFileState::canMoveTo, ImportFileState.VERIFIED, ImportFileState.REJECTED);
    }

    /** ROW_IDENTITY parses wait for the 5-row spot check; a footer that disagrees still publishes, then does not foot. */
    @Test
    void unverifiedFilesWaitForTheSpotCheckAndUnfootedStatementsAreKeptApart() {
        replay(ImportFileState::canMoveTo, ImportFileState.PARSED, ImportFileState.UNVERIFIED,
                ImportFileState.PUBLISHED);
        replay(ImportFileState::canMoveTo, ImportFileState.PARSED, ImportFileState.UNVERIFIED,
                ImportFileState.REJECTED);
        replay(ImportFileState::canMoveTo, ImportFileState.PARSED, ImportFileState.REJECTED);
        consumerMoves(StatementState.PUBLISHED, StatementState.DOES_NOT_FOOT, StatementState.POSTED);
        // Drift: the template that parsed a rejected file is suspended until someone re-activates it.
        replay(TemplateState::canMoveTo, TemplateState.ACTIVE, TemplateState.SUSPENDED, TemplateState.ACTIVE);
    }

    /** The PCB bank statement, the claim response and the go-live files. */
    @Test
    void bankResponseAndGoLiveStatementsReachClosed() {
        consumerMoves(StatementState.PUBLISHED, StatementState.MATCHED, StatementState.CLOSED);
        consumerMoves(StatementState.PUBLISHED, StatementState.POSTED, StatementState.CLOSED);
    }

    @Test
    void transitionJobsCarryOnlyConsumerMoves() {
        UUID id = UUID.randomUUID();
        assertThat(new TransitionStatement(id, StatementState.POSTED, StatementState.BANKED, Actor.RULE,
                "Bank credit matched").to()).isEqualTo(StatementState.BANKED);
        assertThatThrownBy(() -> new TransitionStatement(id, StatementState.PENDING, StatementState.PUBLISHED,
                Actor.SYSTEM, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TransitionStatement(id, StatementState.CLOSED, StatementState.POSTED,
                Actor.SYSTEM, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TransitionStatement(id, StatementState.PUBLISHED, StatementState.MATCHED,
                "ROBOT", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TransitionStatement(id, StatementState.PUBLISHED, StatementState.MATCHED,
                Actor.RULE, "x".repeat(501))).isInstanceOf(IllegalArgumentException.class);
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    private static <S extends Enum<S>> Map<S, Set<S>> table(S[] states, Function<S, Set<S>> next) {
        java.util.Map<S, Set<S>> table = new java.util.HashMap<>();
        for (S state : states) {
            table.put(state, Set.copyOf(next.apply(state)));
        }
        return table;
    }

    private static <S> Set<S> reachable(S start, Function<S, Set<S>> next) {
        Set<S> seen = new java.util.HashSet<>();
        Queue<S> queue = new ArrayDeque<>(List.of(start));
        while (!queue.isEmpty()) {
            S state = queue.remove();
            if (seen.add(state)) {
                queue.addAll(next.apply(state));
            }
        }
        return seen;
    }

    @SafeVarargs
    private static <S> void replay(BiPredicate<S, S> canMove, S... path) {
        for (int i = 1; i < path.length; i++) {
            assertThat(canMove.test(path[i - 1], path[i])).as(path[i - 1] + " -> " + path[i]).isTrue();
        }
    }

    private static void consumerMoves(StatementState... path) {
        for (int i = 1; i < path.length; i++) {
            assertThat(new TransitionStatement(UUID.randomUUID(), path[i - 1], path[i], Actor.RULE, "tour").to())
                    .isEqualTo(path[i]);
        }
    }
}
