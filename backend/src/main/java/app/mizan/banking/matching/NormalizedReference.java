package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strategy 2: as the exact reference, compared on {@code ArabicText.normalizeForMatch} forms with separators removed
 * (spaces, Arabic-Indic digits, case, dashes and slashes), so "swf 2026 09" or "SWF/2026/09" find {@code SWF-2026-09}.
 * Token boundaries are kept: a compact item token must equal a compact line token or a run of adjacent ones.
 */
public final class NormalizedReference implements MatchStrategy {

    @Override
    public MatchStrategyKind kind() {
        return MatchStrategyKind.NORMALIZED_REFERENCE;
    }

    @Override
    public Outcome solve(LineView line, CandidatePool pool, Budget budget) {
        Set<String> tokens = ReferenceTokens.compact(line);
        List<Solution> solutions = new ArrayList<>();
        for (CandidateItem item : pool.openItems()) {
            long available = pool.available(item);
            if (!Singles.sameSign(line, available)) {
                continue;
            }
            String token = ReferenceTokens.compact(item.token());
            if (token.length() < ReferenceTokens.MIN_COMPACT_LENGTH || !tokens.contains(token)) {
                continue;
            }
            long tolerance = pool.tolerances().tolerance(item.partyId(), line.valueDate(), line.amountMinor());
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("matchedToken", token);
            evidence.put("toleranceSource", pool.tolerances().source(item.partyId(), line.valueDate()));
            evidence.put("dateDistanceBd", pool.businessDays(item.openedOn(), line.valueDate()));
            solutions.add(Singles.of(line, item, available, tolerance, evidence));
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("candidates", solutions.size());
        return new Outcome(kind(), solutions, true, evidence);
    }
}
