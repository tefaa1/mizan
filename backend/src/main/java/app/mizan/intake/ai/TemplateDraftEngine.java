package app.mizan.intake.ai;

import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiTraceKind;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.ai.TemplateDraftValidators.Checked;
import app.mizan.intake.ai.TemplateDraftValidators.Failure;
import app.mizan.intake.ai.TemplateDraftValidators.Verdict;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDslRules;
import app.mizan.intake.internal.template.TemplateDslRules.Problem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The flow of r3.md 4.1 without a database: ask, validate, run the oracle, and once more with the failures. The service
 * runs it on the gateway; the eval replay runs it on fixtures. There are at most two calls.
 */
final class TemplateDraftEngine {

    static final int MAX_TURNS = 2;

    /** One call of the model. */
    @FunctionalInterface
    interface Model {
        AiResult<TemplateDraft> ask(AiPrompt prompt, int turn);
    }

    /** A8: parses the real file with the template and runs the oracle; nothing is stored. */
    @FunctionalInterface
    interface OracleCheck {
        OracleVerdict check(StatementKind kind, TemplateDsl dsl);
    }

    /** @param params the tier tried with expected and computed values, from Java; never a cell text */
    record OracleVerdict(boolean passed, OracleMethod method, String badge, Map<String, Object> params) {
    }

    /** Where the engine reports: the trace, and Java's verdict on each call. */
    interface Listener {
        void trace(AiTraceKind kind, String actor, Map<String, Object> payload);

        void verdict(AiResult<TemplateDraft> call, AiOutcome outcome, String detail);
    }

    /**
     * @param dsl      the accepted template, null when none was
     * @param failure  reason key when nothing was accepted
     * @param outcomes Java's verdict of each turn
     */
    record Outcome(TemplateDsl dsl, StatementKind kind, OracleMethod method, String failure, AiProvenance provenance,
            List<AiOutcome> outcomes) {
    }

    private TemplateDraftEngine() {
    }

    static Outcome run(MaskedFile file, byte[] bytes, StatementKind hint, Model model, OracleCheck oracle,
            Listener listener) {
        List<AiOutcome> outcomes = new ArrayList<>();
        AiPrompt prompt = TemplateDraftPrompts.first(file, hint);
        AiProvenance provenance = null;
        String failure = null;
        boolean oracleRefused = false;
        for (int turn = 1; turn <= MAX_TURNS; turn++) {
            AiResult<TemplateDraft> result = model.ask(prompt, turn);
            provenance = result.meta().provenance() != null ? result.meta().provenance() : provenance;
            TemplateDraft draft = result.value();
            if (result.meta().outcome() != AiOutcome.OK || draft == null) {
                outcomes.add(result.meta().outcome());
                return new Outcome(null, null, null, switch (result.meta().outcome()) {
                    case REFUSED -> "refused";
                    case MAX_TOKENS -> "max_tokens";
                    case FALLBACK_PATH -> result.meta().detail() == null ? "ai_unavailable" : result.meta().detail();
                    case REJECTED_BY_VALIDATOR -> "schema_mismatch";
                    default -> "model_error";
                }, provenance, outcomes);
            }
            if (draft.isNone()) {
                outcomes.add(AiOutcome.REJECTED_BY_VALIDATOR);
                listener.verdict(result, AiOutcome.REJECTED_BY_VALIDATOR, "no_proposal");
                return new Outcome(null, null, null, "no_proposal", provenance, outcomes);
            }
            Checked checked = TemplateDraftValidators.check(draft, file, hint);
            List<Failure> failures = new ArrayList<>();
            for (Verdict verdict : checked.verdicts()) {
                report(listener, verdict.name(), verdict.passed(), verdict.passed() ? "passed"
                        : verdict.failures().stream().map(TemplateDraftEngine::text).collect(Collectors.joining("; ")));
                failures.addAll(verdict.failures());
            }
            TemplateDsl dsl = failures.isEmpty() ? dsl(draft, file, checked, bytes, failures) : null;
            if (dsl == null && checked.passed()) {
                report(listener, "template_rules", false, text(failures.getLast()));
            }
            OracleVerdict verdict = null;
            if (dsl != null) {
                verdict = oracle.check(checked.kind(), dsl);
                // a repair may not pass by hiding the totals that refused the first answer
                boolean hidden = oracleRefused && draft.totals().kind() == TemplateDraft.TotalsKind.NONE;
                report(listener, "oracle", verdict.passed() && !hidden, hidden ? "The totals were dropped"
                        : verdict.badge());
                if (!verdict.passed() || hidden) {
                    failures.add(new Failure("oracle", hidden ? "totals_dropped" : "oracle_failed", "statement",
                            verdict.params(), null));
                }
                oracleRefused = !verdict.passed();
            }
            if (failures.isEmpty()) {
                outcomes.add(AiOutcome.OK);
                listener.verdict(result, AiOutcome.OK, verdict.method().name());
                return new Outcome(dsl, checked.kind(), verdict.method(), null, provenance, outcomes);
            }
            failures.forEach(f -> rejected(listener, f));
            failure = failures.getFirst().reason();
            outcomes.add(AiOutcome.REJECTED_BY_VALIDATOR);
            listener.verdict(result, AiOutcome.REJECTED_BY_VALIDATOR, failure);
            prompt = TemplateDraftPrompts.repair(file, hint, draft, failures);
        }
        return new Outcome(null, null, null, failure, provenance, outcomes);
    }

    private static TemplateDsl dsl(TemplateDraft draft, MaskedFile file, Checked checked, byte[] bytes,
            List<Failure> failures) {
        TemplateDsl dsl;
        List<Problem> problems;
        try {
            dsl = TemplateDraftDsl.convert(draft, file, checked.kind(), checked.columns(), bytes);
            problems = TemplateDslRules.check(checked.kind(), dsl);
        } catch (IllegalArgumentException e) {
            dsl = null;
            problems = List.of(new Problem("dsl", e.getMessage()));
        }
        for (Problem problem : problems) {
            failures.add(new Failure("required_fields", "required_field_missing", problem.path(),
                    Map.of("field", problem.path(), "needed", problem.message()), null));
        }
        return problems.isEmpty() ? dsl : null;
    }

    private static String text(Failure failure) {
        return failure.subject() + " " + failure.reason() + (failure.offendingValue() == null ? ""
                : " «" + failure.offendingValue() + "»") + (failure.params().containsKey("rule")
                        ? " " + failure.params().get("rule") : "");
    }

    private static void report(Listener listener, String name, boolean passed, String detail) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        payload.put("passed", passed);
        payload.put("detail", detail);
        listener.trace(AiTraceKind.VALIDATOR, "RULE", payload);
    }

    private static void rejected(Listener listener, Failure failure) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", failure.subject());
        payload.put("validator", failure.validator());
        payload.put("reason", failure.reason());
        payload.put("params", failure.params());
        payload.put("offendingValue", failure.offendingValue());
        listener.trace(AiTraceKind.REJECTED, "RULE", payload);
    }
}
