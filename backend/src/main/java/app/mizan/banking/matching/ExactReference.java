package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strategy 1: an item whose key token (the segment after the last {@code :}) equals a token of the line's reference or
 * narration, case-sensitive. No date window: a reference is strong evidence. Two items with the token: ambiguous.
 */
public final class ExactReference implements MatchStrategy {

    @Override
    public MatchStrategyKind kind() {
        return MatchStrategyKind.EXACT_REFERENCE;
    }

    @Override
    public Outcome solve(LineView line, CandidatePool pool, Budget budget) {
        Set<String> tokens = ReferenceTokens.raw(line);
        List<Solution> solutions = new ArrayList<>();
        for (CandidateItem item : pool.openItems()) {
            long available = pool.available(item);
            if (!Singles.sameSign(line, available) || !tokens.contains(item.token())) {
                continue;
            }
            long tolerance = pool.tolerances().tolerance(item.partyId(), line.valueDate(), line.amountMinor());
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("matchedToken", item.token());
            evidence.put("toleranceSource", pool.tolerances().source(item.partyId(), line.valueDate()));
            evidence.put("dateDistanceBd", pool.businessDays(item.openedOn(), line.valueDate()));
            solutions.add(Singles.of(line, item, available, tolerance, evidence));
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("lineTokens", List.copyOf(tokens));
        evidence.put("candidates", solutions.size());
        return new Outcome(kind(), solutions, true, evidence);
    }
}
