package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strategy 3: single items of the line's sign inside the date window whose available amount is the bank amount within
 * the contract tolerance. One: a solution; two or more: ambiguous.
 */
public final class AmountDate implements MatchStrategy {

    @Override
    public MatchStrategyKind kind() {
        return MatchStrategyKind.AMOUNT_DATE;
    }

    @Override
    public Outcome solve(LineView line, CandidatePool pool, Budget budget) {
        List<Solution> solutions = new ArrayList<>();
        int inWindow = 0;
        for (CandidateItem item : pool.amountItems()) {
            long available = pool.available(item);
            if (!Singles.sameSign(line, available) || !item.inWindow(line.valueDate())) {
                continue;
            }
            inWindow++;
            long tolerance = pool.tolerances().tolerance(item.partyId(), line.valueDate(), line.amountMinor());
            if (Math.abs(line.amountMinor() - available) > tolerance) {
                continue;
            }
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("dateDistanceBd", pool.businessDays(item.openedOn(), line.valueDate()));
            evidence.put("window", Map.of("from", item.windowFrom().toString(), "to", item.windowTo().toString()));
            evidence.put("toleranceSource", pool.tolerances().source(item.partyId(), line.valueDate()));
            solutions.add(Singles.of(line, item, available, tolerance, evidence));
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("candidates", inWindow);
        return new Outcome(kind(), solutions, true, evidence);
    }
}
